package com.examprep.services;

import com.examprep.dto.attempt.AttemptRequests;
import com.examprep.dto.attempt.AttemptResponses;
import com.examprep.dto.attempt.Snapshots;
import com.examprep.entities.AttemptAnswer;
import com.examprep.entities.Exam;
import com.examprep.entities.ExamAttempt;
import com.examprep.exceptions.ForbiddenException;
import com.examprep.exceptions.ResourceConflictException;
import com.examprep.exceptions.ResourceNotFoundException;
import com.examprep.repositories.AttemptAnswerRepository;
import com.examprep.repositories.ExamAttemptRepository;
import com.examprep.services.student.QuestionReviewRecorder;
import com.examprep.util.MicroBatchExecutor;
import com.examprep.util.attempt.AnswerResponseValidator;
import com.examprep.util.attempt.AttemptGrader;
import com.examprep.util.attempt.AttemptJdbcSupport;
import com.examprep.util.attempt.AttemptScoring;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.PreDestroy;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Grades and closes an attempt (spec 6.4 rules 3-5, 6.3 "410 ATTEMPT_EXPIRED").
 *
 * <p>Sandbox judging happens between transactions. A final attempt lock protects the write
 * and verifies that the judged source still matches the saved draft.</p>
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AttemptAutoSubmitter {

    /** Past {@code deadlineAt} the student may still save (spec 6.3: 410 past deadline + 5s). */
    public static final long EXPIRY_GRACE_SECONDS = 5;
    private static final long CODE_JUDGING_LEASE_SECONDS = 600;
    private static final Set<String> UNTIMED_MODES = Set.of("PRACTICE", "SMART_PRACTICE", "MATERIAL_QUIZ", "REVIEW");
    private static final Set<String> CHOICE_TYPES = Set.of("SINGLE_CHOICE", "MULTIPLE_CHOICE", "TRUE_FALSE", "ORDERING");

    private static final String STATUS_SUBMITTED = "SUBMITTED";
    private static final String STATUS_COMPLETED = "COMPLETED";
    private static final String GRADING_AUTO = "AUTO";
    private static final String GRADING_PENDING_AI = "PENDING_AI";

    private static final String PG_BATCH_READ_LOCK_SQL = """
            WITH locked_attempts AS MATERIALIZED (
                SELECT a.attempt_id, a.exam_id, a.user_id, a.status, a.deadline_at, a.submitted_at,
                       a.auto_submitted, a.exam_snapshot, a.total_score, a.mode, a.take_as,
                       a.code_judging_until, a.code_judging_token
                FROM exam_attempts a
                WHERE a.attempt_id = ANY(?::bigint[])
                ORDER BY a.attempt_id
                FOR UPDATE OF a
            )
            SELECT a.attempt_id, a.exam_id, a.user_id, a.status, a.deadline_at, a.submitted_at,
                   a.auto_submitted, a.exam_snapshot, a.total_score, a.mode, a.take_as,
                   a.code_judging_until, a.code_judging_token,
                   e.duration_minutes, e.max_score AS exam_max_score,
                   aa.attempt_answer_id, aa.question_id, aa.response, aa.display_snapshot,
                   aa.key_snapshot, aa.draft_seq, aa.weight_snapshot, aa.grading_status,
                   aa.graded_at, aa.score_earned, aa.is_correct, aa.is_locked,
                   q.question_type
            FROM locked_attempts a
            LEFT JOIN exams e ON e.exam_id = a.exam_id
            -- A pending autosave can commit while this statement waits on the attempt.
            -- Lock the answer rows too so grading sees the newly committed drafts.
            LEFT JOIN LATERAL (
                SELECT ans.attempt_answer_id, ans.question_id, ans.response, ans.display_snapshot,
                       ans.key_snapshot, ans.draft_seq, ans.weight_snapshot, ans.grading_status,
                       ans.graded_at, ans.score_earned, ans.is_correct, ans.is_locked
                FROM attempt_answers ans
                WHERE ans.attempt_id = a.attempt_id
                ORDER BY ans.attempt_answer_id
                FOR UPDATE OF ans
            ) aa ON true
            LEFT JOIN questions q ON q.question_id = aa.question_id
            ORDER BY a.attempt_id, aa.attempt_answer_id
            """;

    private static final String PG_BATCH_WRITE_CTE_SQL = """
            WITH upd_answers AS (
                UPDATE attempt_answers aa
                SET response = v.resp::jsonb,
                    draft_seq = v.seq,
                    score_earned = v.score,
                    is_correct = v.correct,
                    grading_status = v.gstatus
                FROM UNNEST(?::bigint[], ?::text[], ?::int[], ?::numeric[], ?::boolean[], ?::varchar[])
                     AS v(id, resp, seq, score, correct, gstatus)
                WHERE aa.attempt_answer_id = v.id
            ),
            upsert_wrong_reviews AS (
                INSERT INTO question_review (student_id, question_id, status, bookmark, wrong_count,
                    last_wrong_choice, correct_streak, first_wrong_at, last_practiced_at)
                SELECT w.uid, w.qid, 'WRONG_BOOKMARKED', false, 1, w.choice, 0,
                       (w.ts::timestamptz AT TIME ZONE 'UTC'),
                       (w.ts::timestamptz AT TIME ZONE 'UTC')
                FROM UNNEST(?::bigint[], ?::bigint[], ?::varchar[], ?::text[]) AS w(uid, qid, choice, ts)
                ON CONFLICT (student_id, question_id) DO UPDATE SET
                    status = 'WRONG_BOOKMARKED',
                    wrong_count = question_review.wrong_count + 1,
                    last_wrong_choice = EXCLUDED.last_wrong_choice,
                    correct_streak = 0,
                    last_practiced_at = EXCLUDED.last_practiced_at
            ),
            upd_right_reviews AS (
                UPDATE question_review qr
                SET last_practiced_at = (r.ts::timestamptz AT TIME ZONE 'UTC'),
                    correct_streak = CASE
                        WHEN qr.status = 'WRONG_BOOKMARKED' THEN qr.correct_streak + 1
                        ELSE qr.correct_streak
                    END,
                    status = CASE
                        WHEN qr.status = 'WRONG_BOOKMARKED' AND qr.correct_streak + 1 >= %d THEN 'ANSWERED_BOOKMARKED'
                        ELSE qr.status
                    END
                FROM UNNEST(?::bigint[], ?::bigint[], ?::text[]) AS r(uid, qid, ts)
                WHERE qr.student_id = r.uid
                  AND qr.question_id = r.qid
            )
            UPDATE exam_attempts ea
            SET total_score = u.total_score,
                submitted_at = (u.submitted_at::timestamptz AT TIME ZONE 'UTC'),
                submit_time = (u.submitted_at::timestamptz AT TIME ZONE 'UTC'),
                auto_submitted = u.auto_submitted,
                status = u.status,
                code_judging_token = NULL,
                code_judging_until = NULL
            FROM UNNEST(?::bigint[], ?::numeric[], ?::text[], ?::boolean[], ?::varchar[])
                 AS u(attempt_id, total_score, submitted_at, auto_submitted, status)
            WHERE ea.attempt_id = u.attempt_id
            """.formatted(QuestionReviewRecorder.RESOLVE_AFTER);

    private final AttemptPaperFactory paperFactory;
    private final QuestionReviewRecorder reviews;
    private final AttemptAnswerRepository answers;
    private final ExamAttemptRepository attempts;
    private final CodeAnswerJudge judge;
    private final EntityManager entityManager;
    private final PlatformTransactionManager transactionManager;
    private final JdbcTemplate jdbc;
    private final AttemptPaperCache paperCache;
    private final ExecutorService expiredPool = Executors.newFixedThreadPool(4, task -> {
        Thread thread = new Thread(task, "code-auto-submit");
        thread.setDaemon(true);
        return thread;
    });

    private volatile Boolean postgresDetected;
    private volatile MicroBatchExecutor<SubmitItem, SubmitOutcome> submitBatcher;

    @PreDestroy
    void shutdown() {
        expiredPool.shutdownNow();
    }

    /** True past {@code deadlineAt + 5s}: from then on the server refuses further saves. */
    public boolean isExpired(ExamAttempt attempt, Instant now) {
        if (attempt == null || attempt.getDeadlineAt() == null
                || !now.isAfter(attempt.getDeadlineAt().plusSeconds(EXPIRY_GRACE_SECONDS))) {
            return false;
        }
        String mode = attempt.getMode();
        if (mode != null && UNTIMED_MODES.contains(mode)) {
            if (!"MATERIAL_QUIZ".equals(mode) || !"EXAM".equals(attempt.getTakeAs())) {
                return false;
            }
        }
        Exam exam = attempt.getExam();
        if (exam != null && exam.getDurationMinutes() == null) {
            return false;
        }
        return true;
    }

    private static boolean isExpiredRaw(Instant deadlineAt, String mode, String takeAs,
                                        Long examId, Integer durationMinutes, Instant now) {
        if (deadlineAt == null || !now.isAfter(deadlineAt.plusSeconds(EXPIRY_GRACE_SECONDS))) {
            return false;
        }
        if (mode != null && UNTIMED_MODES.contains(mode)) {
            if (!"MATERIAL_QUIZ".equals(mode) || !"EXAM".equals(takeAs)) {
                return false;
            }
        }
        if (examId != null && durationMinutes == null) {
            return false;
        }
        return true;
    }

    public boolean codeJudgingInProgress(ExamAttempt attempt, Instant now) {
        return attempt.getCodeJudgingUntil() != null && now.isBefore(attempt.getCodeJudgingUntil());
    }

    boolean hasUngradedCode(List<AttemptAnswer> rows) {
        return rows.stream().anyMatch(row -> (row.getGradedAt() == null || row.getScoreEarned() == null)
                && row.getResponse() != null && judge.isCode(row) && !judge.source(row).isBlank());
    }

    public void closeExpired(Long attemptId, Long userId, Instant now) {
        close(attemptId, userId, now, true, null);
    }

    @Scheduled(initialDelayString = "${app.code-exam.auto-submit-ms:15000}",
            fixedDelayString = "${app.code-exam.auto-submit-ms:15000}")
    public void closeExpiredCodeAttempts() {
        Instant now = Instant.now();
        List<Long> due = attempts.findExpiredCodeAttemptIds(now.minusSeconds(EXPIRY_GRACE_SECONDS), now,
                PageRequest.of(0, 25));
        if (due.isEmpty()) {
            return;
        }
        // Keep single items or @Transactional test calls on the caller thread; fan out scheduled batches concurrently.
        if (due.size() == 1 || TransactionSynchronizationManager.isActualTransactionActive()) {
            for (Long id : due) {
                closeExpiredSafe(id, now);
            }
            return;
        }
        List<CompletableFuture<Void>> futures = due.stream()
                .map(id -> CompletableFuture.runAsync(() -> closeExpiredSafe(id, now), expiredPool))
                .toList();
        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
    }

    private void closeExpiredSafe(Long id, Instant now) {
        try {
            closeExpired(id, null, now);
        } catch (RuntimeException ex) {
            log.error("Auto-submitting code attempt {} failed", id, ex);
        }
    }

    AttemptResponses.Submitted submit(Long attemptId, Long userId, Instant submittedAt,
                                      Consumer<List<AttemptAnswer>> applyDrafts) {
        return submit(attemptId, userId, submittedAt, null, applyDrafts);
    }

    AttemptResponses.Submitted submit(Long attemptId, Long userId, Instant submittedAt,
                                      AttemptRequests.Submit body,
                                      Consumer<List<AttemptAnswer>> applyDrafts) {
        if (isPostgreSql() && !TransactionSynchronizationManager.isActualTransactionActive()) {
            SubmitOutcome outcome = batcher().execute(
                    new SubmitItem(attemptId, userId, submittedAt, body, new CompletableFuture<>()));
            if (!outcome.fallbackToStandard()) {
                return outcome.submitted();
            }
        }
        CloseStep step = close(attemptId, userId, submittedAt, false, applyDrafts);
        if (step.deferred()) throw new ResourceConflictException("Code judging is already in progress");
        return step.result();
    }

    private record SubmitItem(
            Long attemptId,
            Long userId,
            Instant submittedAt,
            AttemptRequests.Submit body,
            CompletableFuture<SubmitOutcome> future
    ) implements MicroBatchExecutor.Item<SubmitOutcome> {
    }

    private record SubmitOutcome(AttemptResponses.Submitted submitted, boolean fallbackToStandard) {
    }

    private static final class LoadedAnswer {
        final long attemptAnswerId;
        final long questionId;
        final String displaySnapshot;
        final String keySnapshot;
        final BigDecimal weightSnapshot;
        final Instant gradedAt;
        final Boolean isLocked;
        final String dbQuestionType;
        String response;
        Integer draftSeq;
        BigDecimal scoreEarned;
        Boolean isCorrect;
        String gradingStatus;
        Snapshots.DisplayQuestion parsedDisplay;
        String resolvedType;
        boolean dirty;

        LoadedAnswer(long attemptAnswerId, long questionId, String response, String displaySnapshot,
                     String keySnapshot, Integer draftSeq, BigDecimal weightSnapshot,
                     String gradingStatus, Instant gradedAt, BigDecimal scoreEarned,
                     Boolean isCorrect, Boolean isLocked, String dbQuestionType) {
            this.attemptAnswerId = attemptAnswerId;
            this.questionId = questionId;
            this.response = response;
            this.displaySnapshot = displaySnapshot;
            this.keySnapshot = keySnapshot;
            this.draftSeq = draftSeq;
            this.weightSnapshot = weightSnapshot;
            this.gradingStatus = gradingStatus;
            this.gradedAt = gradedAt;
            this.scoreEarned = scoreEarned;
            this.isCorrect = isCorrect;
            this.isLocked = isLocked;
            this.dbQuestionType = dbQuestionType;
        }
    }

    private static final class LoadedAttempt {
        final long attemptId;
        final Long examId;
        final long userId;
        final String status;
        final Instant deadlineAt;
        final Instant submittedAt;
        final Boolean autoSubmitted;
        final String examSnapshot;
        final BigDecimal totalScore;
        final String mode;
        final String takeAs;
        final Instant codeJudgingUntil;
        final Integer durationMinutes;
        final BigDecimal examMaxScore;
        final List<LoadedAnswer> rows = new ArrayList<>();

        LoadedAttempt(long attemptId, Long examId, long userId, String status, Instant deadlineAt,
                      Instant submittedAt, Boolean autoSubmitted, String examSnapshot, BigDecimal totalScore,
                      String mode, String takeAs, Instant codeJudgingUntil,
                      Integer durationMinutes, BigDecimal examMaxScore) {
            this.attemptId = attemptId;
            this.examId = examId;
            this.userId = userId;
            this.status = status;
            this.deadlineAt = deadlineAt;
            this.submittedAt = submittedAt;
            this.autoSubmitted = autoSubmitted;
            this.examSnapshot = examSnapshot;
            this.totalScore = totalScore;
            this.mode = mode;
            this.takeAs = takeAs;
            this.codeJudgingUntil = codeJudgingUntil;
            this.durationMinutes = durationMinutes;
            this.examMaxScore = examMaxScore;
        }
    }

    private record AnswerUpdate(
            long attemptAnswerId, String response, Integer draftSeq,
            BigDecimal scoreEarned, Boolean isCorrect, String gradingStatus) {
    }

    private record UserQuestionKey(long userId, long questionId) {
    }

    private record WrongReview(long userId, long questionId, String choice, Instant ts,
                               String questionType, String response) {
    }

    private record RightReview(long userId, long questionId, Instant ts) {
    }

    private record AttemptUpdate(
            long attemptId, BigDecimal totalScore, Instant submittedAt, boolean autoSubmitted, String status) {
    }

    private void executeSubmitBatch(List<SubmitItem> batch) {
        List<Runnable> postCommitActions = new ArrayList<>(batch.size());
        List<Long> closedAttemptIds = new ArrayList<>(batch.size());

        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            Map<Long, LoadedAttempt> loaded = readAndLockBatch(batch);
            List<AnswerUpdate> answerUpdates = new ArrayList<>();
            Map<UserQuestionKey, WrongReview> wrongByQuestion = new LinkedHashMap<>();
            List<RightReview> rightReviews = new ArrayList<>();
            List<AttemptUpdate> attemptUpdates = new ArrayList<>();
            Set<Long> missingChoiceQids = new HashSet<>();

            for (SubmitItem item : batch) {
                LoadedAttempt la = loaded.get(item.attemptId());
                if (la == null) {
                    postCommitActions.add(() -> item.future().completeExceptionally(
                            new ResourceNotFoundException("Attempt not found")));
                    continue;
                }
                if (item.userId() != null && !Objects.equals(la.userId, item.userId())) {
                    postCommitActions.add(() -> item.future().completeExceptionally(
                            new ForbiddenException("Attempt belongs to another student")));
                    continue;
                }
                if (!"IN_PROGRESS".equals(la.status)) {
                    AttemptResponses.Submitted view = submittedViewRaw(la);
                    postCommitActions.add(() -> item.future().complete(new SubmitOutcome(view, false)));
                    continue;
                }
                if (la.codeJudgingUntil != null && Instant.now().isBefore(la.codeJudgingUntil)) {
                    postCommitActions.add(() -> item.future().completeExceptionally(
                            new ResourceConflictException("Code judging is already in progress")));
                    continue;
                }
                boolean expired = isExpiredRaw(
                        la.deadlineAt, la.mode, la.takeAs, la.examId, la.durationMinutes, item.submittedAt());
                if (needsCodeFallback(la, item.body(), expired)) {
                    postCommitActions.add(() -> item.future().complete(new SubmitOutcome(null, true)));
                    continue;
                }

                if (!expired && item.body() != null && item.body().answers() != null && !item.body().answers().isEmpty()) {
                    applyDraftsRaw(la.rows, item.body().answers());
                }

                AttemptResponses.Submitted submittedResult = gradeRawAttempt(
                        la, item.submittedAt(), expired,
                        answerUpdates, wrongByQuestion, rightReviews, missingChoiceQids);
                attemptUpdates.add(new AttemptUpdate(
                        la.attemptId, submittedResult.totalScore(), submittedResult.submittedAt(),
                        submittedResult.autoSubmitted(), submittedResult.status()));
                closedAttemptIds.add(la.attemptId);
                postCommitActions.add(() -> item.future().complete(new SubmitOutcome(submittedResult, false)));
            }

            if (!missingChoiceQids.isEmpty()) {
                Map<Long, String> fallbackOpts = reviews.optionTexts(missingChoiceQids);
                wrongByQuestion.replaceAll((k, w) -> w.choice() != null ? w : new WrongReview(
                        w.userId(), w.questionId(),
                        reviews.describeByType(w.questionType(), w.response(), fallbackOpts),
                        w.ts(), w.questionType(), w.response()));
            }

            if (!attemptUpdates.isEmpty()) {
                writeSubmitBatch(answerUpdates, new ArrayList<>(wrongByQuestion.values()), rightReviews, attemptUpdates);
            }
        });

        for (Long id : closedAttemptIds) {
            paperCache.evict(id);
        }
        for (Runnable action : postCommitActions) {
            action.run();
        }
    }

    private Map<Long, LoadedAttempt> readAndLockBatch(List<SubmitItem> batch) {
        Long[] ids = batch.stream().map(SubmitItem::attemptId).toArray(Long[]::new);
        Map<Long, LoadedAttempt> loaded = new HashMap<>(batch.size() * 2);

        jdbc.execute((Connection conn) -> {
            Array idArr = conn.createArrayOf("bigint", ids);
            try (PreparedStatement ps = conn.prepareStatement(PG_BATCH_READ_LOCK_SQL)) {
                ps.setArray(1, idArr);
                try (ResultSet rs = ps.executeQuery()) {
                    Calendar utcCal = AttemptJdbcSupport.utcCalendar();
                    while (rs.next()) {
                        long attemptId = rs.getLong("attempt_id");
                        LoadedAttempt la = loaded.get(attemptId);
                        if (la == null) {
                            Long examId = rs.getObject("exam_id", Long.class);
                            long userId = rs.getLong("user_id");
                            String st = rs.getString("status");
                            Timestamp dlTs = rs.getTimestamp("deadline_at", utcCal);
                            Timestamp subTs = rs.getTimestamp("submitted_at", utcCal);
                            Boolean autoSub = rs.getObject("auto_submitted", Boolean.class);
                            String examSnap = rs.getString("exam_snapshot");
                            BigDecimal totalScore = rs.getBigDecimal("total_score");
                            String mode = rs.getString("mode");
                            String takeAs = rs.getString("take_as");
                            Timestamp judgeTs = rs.getTimestamp("code_judging_until", utcCal);
                            Integer dur = rs.getObject("duration_minutes", Integer.class);
                            BigDecimal examMax = rs.getBigDecimal("exam_max_score");
                            la = new LoadedAttempt(
                                    attemptId, examId, userId, st,
                                    dlTs == null ? null : dlTs.toInstant(),
                                    subTs == null ? null : subTs.toInstant(),
                                    autoSub, examSnap, totalScore, mode, takeAs,
                                    judgeTs == null ? null : judgeTs.toInstant(),
                                    dur, examMax);
                            loaded.put(attemptId, la);
                        }
                        Long aaId = rs.getObject("attempt_answer_id", Long.class);
                        if (aaId != null) {
                            Timestamp gradedTs = rs.getTimestamp("graded_at", utcCal);
                            la.rows.add(new LoadedAnswer(
                                    aaId,
                                    rs.getLong("question_id"),
                                    rs.getString("response"),
                                    rs.getString("display_snapshot"),
                                    rs.getString("key_snapshot"),
                                    rs.getObject("draft_seq", Integer.class),
                                    rs.getBigDecimal("weight_snapshot"),
                                    rs.getString("grading_status"),
                                    gradedTs == null ? null : gradedTs.toInstant(),
                                    rs.getBigDecimal("score_earned"),
                                    rs.getObject("is_correct", Boolean.class),
                                    rs.getObject("is_locked", Boolean.class),
                                    rs.getString("question_type")));
                        }
                    }
                }
            } finally {
                AttemptJdbcSupport.freeArrays(idArr);
            }
            return null;
        });
        return loaded;
    }

    private boolean needsCodeFallback(LoadedAttempt la, AttemptRequests.Submit body, boolean expired) {
        for (LoadedAnswer row : la.rows) {
            if ("CODE".equals(resolveType(row))) {
                boolean alreadyGraded = row.gradedAt != null && row.scoreEarned != null;
                if (!alreadyGraded) {
                    if (row.response != null && !row.response.isBlank()) {
                        JsonNode node = paperFactory.readResponse(row.response);
                        if (node != null && !node.path("text").asText("").isBlank()) {
                            return true;
                        }
                    }
                    if (!expired && body != null && body.answers() != null) {
                        for (AttemptRequests.Submit.Draft d : body.answers()) {
                            if (d != null && Objects.equals(d.questionId(), row.questionId)) {
                                return true;
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    private String resolveType(LoadedAnswer row) {
        if (row.resolvedType != null) {
            return row.resolvedType;
        }
        Snapshots.DisplayQuestion display = resolveDisplay(row);
        row.resolvedType = display != null && display.questionType() != null
                ? display.questionType() : row.dbQuestionType;
        return row.resolvedType;
    }

    private Snapshots.DisplayQuestion resolveDisplay(LoadedAnswer row) {
        if (row.parsedDisplay == null && row.displaySnapshot != null && !row.displaySnapshot.isBlank()) {
            row.parsedDisplay = paperFactory.read(row.displaySnapshot, Snapshots.DisplayQuestion.class);
        }
        return row.parsedDisplay;
    }

    private void applyDraftsRaw(List<LoadedAnswer> rows, List<AttemptRequests.Submit.Draft> drafts) {
        Map<Long, LoadedAnswer> byQuestion = new HashMap<>(rows.size() * 2);
        for (LoadedAnswer row : rows) {
            byQuestion.put(row.questionId, row);
        }
        for (AttemptRequests.Submit.Draft draft : drafts) {
            if (draft == null || draft.questionId() == null) {
                continue;
            }
            LoadedAnswer row = byQuestion.get(draft.questionId());
            if (row == null || Boolean.TRUE.equals(row.isLocked)) {
                continue;
            }
            Snapshots.DisplayQuestion display = resolveDisplay(row);
            String type = resolveType(row);
            if (row.gradedAt != null && "CODE".equals(type)) {
                continue;
            }
            if (AnswerResponseValidator.validate(type, draft.response(), display).isPresent()) {
                continue;
            }
            if (draft.seq() != null && row.draftSeq != null && row.draftSeq >= draft.seq()) {
                continue;
            }
            row.response = AnswerResponseValidator.isEmpty(draft.response())
                    ? null : paperFactory.writeResponse(draft.response());
            if (draft.seq() != null) {
                row.draftSeq = draft.seq();
            }
            row.dirty = true;
        }
    }

    private AttemptResponses.Submitted gradeRawAttempt(
            LoadedAttempt la,
            Instant now,
            boolean expired,
            List<AnswerUpdate> answerUpdates,
            Map<UserQuestionKey, WrongReview> wrongByQuestion,
            List<RightReview> rightReviews,
            Set<Long> missingChoiceQids) {
        BigDecimal maxScore = maxScoreRaw(la);
        List<BigDecimal> weights = new ArrayList<>(la.rows.size());
        for (LoadedAnswer row : la.rows) {
            weights.add(row.weightSnapshot);
        }
        BigDecimal totalWeight = AttemptScoring.totalWeight(weights);

        boolean waitingForAi = false;
        List<BigDecimal> scores = new ArrayList<>(la.rows.size());
        BigDecimal pendingWeight = BigDecimal.ZERO;
        Instant storedTime = now.truncatedTo(ChronoUnit.MICROS);

        for (LoadedAnswer row : la.rows) {
            if (row.gradedAt != null && row.scoreEarned != null) {
                scores.add(AttemptScoring.contribution(row.weightSnapshot, totalWeight, maxScore, row.scoreEarned));
                if (row.dirty) {
                    answerUpdates.add(new AnswerUpdate(row.attemptAnswerId, row.response, row.draftSeq,
                            row.scoreEarned, row.isCorrect, row.gradingStatus));
                }
                continue;
            }
            JsonNode response = paperFactory.readResponse(row.response);
            boolean empty = AnswerResponseValidator.isEmpty(response);
            String type = empty ? null : resolveType(row);

            BigDecimal rawScore;
            if (empty || "CODE".equals(type)) {
                rawScore = BigDecimal.ZERO;
                row.scoreEarned = rawScore;
                row.isCorrect = false;
                row.gradingStatus = GRADING_AUTO;
            } else if (AttemptGrader.isRubricType(type)) {
                rawScore = null;
                row.scoreEarned = null;
                row.isCorrect = null;
                row.gradingStatus = GRADING_PENDING_AI;
                waitingForAi = true;
                if (row.weightSnapshot != null && row.weightSnapshot.signum() > 0) {
                    pendingWeight = pendingWeight.add(row.weightSnapshot);
                }
            } else {
                Snapshots.KeySnapshot key = paperFactory.read(row.keySnapshot, Snapshots.KeySnapshot.class);
                BigDecimal maxPoints = AttemptScoring.questionPointsExact(row.weightSnapshot, totalWeight, maxScore);
                AttemptGrader.Grade grade = AttemptGrader.grade(type, response, key, maxPoints);
                rawScore = grade.score();
                row.scoreEarned = AttemptScoring.output(rawScore);
                row.isCorrect = grade.correct();
                row.gradingStatus = GRADING_AUTO;
            }

            answerUpdates.add(new AnswerUpdate(row.attemptAnswerId, row.response, row.draftSeq,
                    row.scoreEarned, row.isCorrect, row.gradingStatus));

            if (row.isCorrect != null) {
                if (!row.isCorrect) {
                    String choiceText = describeWrongFast(row, type, response, missingChoiceQids);
                    wrongByQuestion.put(new UserQuestionKey(la.userId, row.questionId), new WrongReview(
                            la.userId, row.questionId, choiceText, storedTime, type, row.response));
                } else {
                    rightReviews.add(new RightReview(la.userId, row.questionId, storedTime));
                }
            }
            if (rawScore != null) {
                scores.add(rawScore);
            }
        }

        BigDecimal totalScore = AttemptScoring.output(AttemptScoring.sumScores(scores));
        String finalStatus = waitingForAi ? STATUS_SUBMITTED : STATUS_COMPLETED;
        BigDecimal pendingPoints = AttemptScoring.output(
                AttemptScoring.pendingPoints(pendingWeight, totalWeight, maxScore));

        return new AttemptResponses.Submitted(
                la.attemptId,
                finalStatus,
                totalScore,
                pendingPoints,
                AttemptScoring.output(maxScore),
                expired,
                storedTime,
                la.takeAs);
    }

    private String describeWrongFast(LoadedAnswer row, String type, JsonNode response, Set<Long> missingChoiceQids) {
        if (row.response == null || row.response.isBlank()) {
            return "(blank)";
        }
        if (type != null && CHOICE_TYPES.contains(type)) {
            Map<Long, String> opts = optionTextsFromDisplay(resolveDisplay(row));
            if (hasAllOptionTexts(type, response, opts)) {
                return reviews.describeByType(type, row.response, opts);
            }
            missingChoiceQids.add(row.questionId);
            return null;
        }
        return reviews.describeByType(type, row.response, Map.of());
    }

    private static Map<Long, String> optionTextsFromDisplay(Snapshots.DisplayQuestion display) {
        if (display == null || display.options() == null || display.options().isEmpty()) {
            return Map.of();
        }
        Map<Long, String> map = new HashMap<>(display.options().size() * 2);
        for (Snapshots.DisplayOption opt : display.options()) {
            if (opt != null && opt.optionId() != null) {
                map.put(opt.optionId(), opt.optionText());
            }
        }
        return map;
    }

    private static boolean hasAllOptionTexts(String type, JsonNode response, Map<Long, String> opts) {
        if (response == null) return true;
        JsonNode ids = "ORDERING".equals(type) ? response.path("orderedOptionIds") : response.path("selectedOptionIds");
        if (!ids.isArray()) return true;
        for (JsonNode id : ids) {
            if (!opts.containsKey(id.asLong())) {
                return false;
            }
        }
        return true;
    }

    private void writeSubmitBatch(
            List<AnswerUpdate> answerUpdates,
            List<WrongReview> wrongReviews,
            List<RightReview> rightReviews,
            List<AttemptUpdate> attemptUpdates) {
        int aLen = answerUpdates.size();
        Long[] aaIds = new Long[aLen];
        String[] resps = new String[aLen];
        Integer[] seqs = new Integer[aLen];
        BigDecimal[] scores = new BigDecimal[aLen];
        Boolean[] corrects = new Boolean[aLen];
        String[] gStatuses = new String[aLen];
        for (int i = 0; i < aLen; i++) {
            AnswerUpdate u = answerUpdates.get(i);
            aaIds[i] = u.attemptAnswerId();
            resps[i] = u.response();
            seqs[i] = u.draftSeq();
            scores[i] = u.scoreEarned();
            corrects[i] = u.isCorrect();
            gStatuses[i] = u.gradingStatus();
        }

        int wLen = wrongReviews.size();
        Long[] wUids = new Long[wLen];
        Long[] wQids = new Long[wLen];
        String[] wChoices = new String[wLen];
        String[] wTs = new String[wLen];
        for (int i = 0; i < wLen; i++) {
            WrongReview w = wrongReviews.get(i);
            wUids[i] = w.userId();
            wQids[i] = w.questionId();
            wChoices[i] = w.choice();
            wTs[i] = w.ts().toString();
        }

        int rLen = rightReviews.size();
        Long[] rUids = new Long[rLen];
        Long[] rQids = new Long[rLen];
        String[] rTs = new String[rLen];
        for (int i = 0; i < rLen; i++) {
            RightReview r = rightReviews.get(i);
            rUids[i] = r.userId();
            rQids[i] = r.questionId();
            rTs[i] = r.ts().toString();
        }

        int atLen = attemptUpdates.size();
        Long[] atIds = new Long[atLen];
        BigDecimal[] atScores = new BigDecimal[atLen];
        String[] atSubs = new String[atLen];
        Boolean[] atAutos = new Boolean[atLen];
        String[] atStatuses = new String[atLen];
        for (int i = 0; i < atLen; i++) {
            AttemptUpdate a = attemptUpdates.get(i);
            atIds[i] = a.attemptId();
            atScores[i] = a.totalScore();
            atSubs[i] = a.submittedAt().toString();
            atAutos[i] = a.autoSubmitted();
            atStatuses[i] = a.status();
        }

        jdbc.execute((Connection conn) -> {
            Array[] arrs = new Array[] {
                    conn.createArrayOf("bigint", aaIds),
                    conn.createArrayOf("text", resps),
                    conn.createArrayOf("integer", seqs),
                    conn.createArrayOf("numeric", scores),
                    conn.createArrayOf("boolean", corrects),
                    conn.createArrayOf("varchar", gStatuses),
                    conn.createArrayOf("bigint", wUids),
                    conn.createArrayOf("bigint", wQids),
                    conn.createArrayOf("varchar", wChoices),
                    conn.createArrayOf("text", wTs),
                    conn.createArrayOf("bigint", rUids),
                    conn.createArrayOf("bigint", rQids),
                    conn.createArrayOf("text", rTs),
                    conn.createArrayOf("bigint", atIds),
                    conn.createArrayOf("numeric", atScores),
                    conn.createArrayOf("text", atSubs),
                    conn.createArrayOf("boolean", atAutos),
                    conn.createArrayOf("varchar", atStatuses)
            };
            try (PreparedStatement ps = conn.prepareStatement(PG_BATCH_WRITE_CTE_SQL)) {
                for (int i = 0; i < arrs.length; i++) {
                    ps.setArray(i + 1, arrs[i]);
                }
                ps.executeUpdate();
            } finally {
                AttemptJdbcSupport.freeArrays(arrs);
            }
            return null;
        });
    }

    private BigDecimal maxScoreRaw(LoadedAttempt la) {
        Snapshots.ExamSnapshot exam = paperFactory.read(la.examSnapshot, Snapshots.ExamSnapshot.class);
        if (exam != null && exam.maxScore() != null) {
            return exam.maxScore();
        }
        return la.examMaxScore != null ? la.examMaxScore : BigDecimal.valueOf(la.rows.size());
    }

    private AttemptResponses.Submitted submittedViewRaw(LoadedAttempt la) {
        Snapshots.ExamSnapshot exam = paperFactory.read(la.examSnapshot, Snapshots.ExamSnapshot.class);
        BigDecimal maxScore = exam != null && exam.maxScore() != null
                ? exam.maxScore()
                : (la.examMaxScore != null ? la.examMaxScore : BigDecimal.ZERO);
        BigDecimal totalWeight = BigDecimal.ZERO;
        BigDecimal pendingWeight = BigDecimal.ZERO;
        for (LoadedAnswer row : la.rows) {
            BigDecimal weight = row.weightSnapshot;
            if (weight == null || weight.signum() <= 0) {
                continue;
            }
            totalWeight = totalWeight.add(weight);
            if (row.scoreEarned == null) {
                pendingWeight = pendingWeight.add(weight);
            }
        }
        BigDecimal pendingPoints = AttemptScoring.output(
                AttemptScoring.pendingPoints(pendingWeight, totalWeight, maxScore));
        return new AttemptResponses.Submitted(
                la.attemptId,
                la.status,
                AttemptScoring.output(la.totalScore),
                pendingPoints,
                AttemptScoring.output(maxScore),
                la.autoSubmitted,
                la.submittedAt,
                la.takeAs);
    }

    private MicroBatchExecutor<SubmitItem, SubmitOutcome> batcher() {
        MicroBatchExecutor<SubmitItem, SubmitOutcome> existing = submitBatcher;
        if (existing == null) {
            synchronized (this) {
                if (submitBatcher == null) {
                    submitBatcher = new MicroBatchExecutor<>(
                            20, 6, SubmitItem::attemptId, SubmitItem::userId, this::executeSubmitBatch);
                }
                existing = submitBatcher;
            }
        }
        return existing;
    }

    private boolean isPostgreSql() {
        Boolean cached = postgresDetected;
        if (cached != null) {
            return cached;
        }
        boolean pg = AttemptJdbcSupport.isPostgreSql(jdbc == null ? null : jdbc.getDataSource());
        postgresDetected = pg;
        return pg;
    }

    private CloseStep close(Long attemptId, Long userId, Instant submittedAt, boolean expiredOnly,
                  Consumer<List<AttemptAnswer>> applyDrafts) {
        boolean hadOuterTx = TransactionSynchronizationManager.isActualTransactionActive();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        CloseStep step = tx.execute(status -> prepareClose(attemptId, userId, submittedAt, expiredOnly,
                applyDrafts, null, List.of(), Map.of(), hadOuterTx));
        UUID ownerToken = step.token();
        try {
            while (!step.done() && !step.deferred()) {
                List<CodeAnswerJudge.Plan> plans = step.plans();
                Map<Long, CodeAnswerJudge.Verdict> verdicts = judge.judge(plans, true);
                final UUID currentToken = ownerToken;
                step = tx.execute(status -> prepareClose(attemptId, userId, submittedAt, expiredOnly, null,
                        currentToken, plans, verdicts, true));
                if (step.token() != null) {
                    ownerToken = step.token();
                }
            }
            return step;
        } finally {
            if (ownerToken != null && (step == null || !step.done())) {
                final UUID releaseToken = ownerToken;
                try {
                    tx.executeWithoutResult(status -> releaseJudgingIfOwned(attemptId, releaseToken));
                } catch (RuntimeException cleanupEx) {
                    log.warn("Failed to release code judging lock for attempt {}", attemptId, cleanupEx);
                }
            }
        }
    }

    private record CloseStep(boolean done, boolean deferred, UUID token, List<CodeAnswerJudge.Plan> plans,
                             AttemptResponses.Submitted result) {}

    private void releaseJudgingIfOwned(Long attemptId, UUID ownerToken) {
        ExamAttempt attempt = attempts.lockById(attemptId).orElse(null);
        if (attempt == null) {
            return;
        }
        entityManager.refresh(attempt);
        if (ownerToken.equals(attempt.getCodeJudgingToken())) {
            attempt.setCodeJudgingToken(null);
            attempt.setCodeJudgingUntil(null);
            attempts.flush();
        }
    }

    private CloseStep prepareClose(Long attemptId, Long userId, Instant submittedAt, boolean expiredOnly,
                                   Consumer<List<AttemptAnswer>> applyDrafts, UUID ownerToken,
                                   List<CodeAnswerJudge.Plan> judged, Map<Long, CodeAnswerJudge.Verdict> verdicts,
                                   boolean refreshEntities) {
        ExamAttempt attempt = attempts.lockById(attemptId).orElse(null);
        if (attempt == null) {
            if (userId == null) {
                return new CloseStep(true, false, null, List.of(), null);
            }
            throw new ResourceNotFoundException("Attempt not found");
        }
        if (refreshEntities) {
            entityManager.refresh(attempt);
        }
        if (userId != null && !Objects.equals(attempt.getUser().getUserId(), userId)) {
            throw new ForbiddenException("Attempt belongs to another student");
        }
        boolean expired = isExpired(attempt, submittedAt);
        if (!"IN_PROGRESS".equals(attempt.getStatus()) || (expiredOnly && !expired)) {
            return new CloseStep(true, false, null, List.of(),
                    expiredOnly ? null : submitted(attempt, answers.findByAttemptIdOrdered(attemptId)));
        }
        if (ownerToken == null) {
            if (codeJudgingInProgress(attempt, Instant.now())) {
                return new CloseStep(false, true, null, List.of(), null);
            }
        } else if (!ownerToken.equals(attempt.getCodeJudgingToken())) {
            return new CloseStep(false, true, null, List.of(), null);
        }

        List<AttemptAnswer> rows = answers.findByAttemptIdOrdered(attemptId);
        if (!judged.isEmpty() && refreshEntities) {
            // Open EntityManager in View can keep these entities across the two transactions.
            rows.forEach(entityManager::refresh);
        }
        if (!expired && applyDrafts != null) {
            applyDrafts.accept(rows);
            answers.flush();
        }
        List<CodeAnswerJudge.Plan> plans = hasUngradedCode(rows)
                ? judge.prepareDrafts(rows, maxScore(attempt, rows)) : List.of();
        if (!plans.isEmpty() && !plans.equals(judged)) {
            UUID token = ownerToken != null ? ownerToken : UUID.randomUUID();
            attempt.setCodeJudgingToken(token);
            attempt.setCodeJudgingUntil(Instant.now().plusSeconds(CODE_JUDGING_LEASE_SECONDS));
            attempts.flush();
            return new CloseStep(false, false, token, plans, null);
        }
        for (CodeAnswerJudge.Plan plan : plans) {
            AttemptAnswer row = rows.stream().filter(answer -> plan.questionId().equals(answer.getQuestion().getQuestionId()))
                    .findFirst().orElseThrow();
            judge.persist(row, plan, verdicts.get(plan.questionId()), Instant.now());
        }
        gradeAndClose(attempt, rows, submittedAt);
        return new CloseStep(true, false, null, List.of(), expiredOnly ? null : submitted(attempt, rows));
    }

    private BigDecimal maxScore(ExamAttempt attempt, List<AttemptAnswer> rows) {
        Snapshots.ExamSnapshot exam = paperFactory.read(attempt.getExamSnapshot(), Snapshots.ExamSnapshot.class);
        if (exam != null && exam.maxScore() != null) {
            return exam.maxScore();
        }
        return attempt.getExam() != null && attempt.getExam().getMaxScore() != null
                ? attempt.getExam().getMaxScore() : BigDecimal.valueOf(rows.size());
    }

    /**
     * Grades every answer of the attempt and closes it (spec 6.4 rule 3):
     *
     * <ul>
     *   <li>no answer → {@code score 0}, {@code isCorrect = false}, {@code grading_status = AUTO}
     *       (an unanswered essay does not wait for the AI worker);</li>
     *   <li>quiz question → all-or-nothing against {@code key_snapshot}, {@code score = P_q} or 0;</li>
     *   <li>rubric question (ESSAY/DIAGRAM) with an answer → {@code PENDING_AI},
     *       {@code score = null}; no AI call here (spec 0.3 rule 7).</li>
     * </ul>
     *
     * <p>Scores only ever come from {@code exam_snapshot.maxScore} and {@code weight_snapshot}
     * (spec 0.3 rule 6). The attempt ends {@code SUBMITTED} while a rubric answer waits for the
     * AI worker, {@code COMPLETED} otherwise.</p>
     */
    public void gradeAndClose(ExamAttempt attempt, List<AttemptAnswer> rows, Instant now) {
        BigDecimal maxScore = maxScore(attempt, rows);

        List<BigDecimal> weights = rows.stream().map(AttemptAnswer::getWeightSnapshot).toList();
        BigDecimal totalWeight = AttemptScoring.totalWeight(weights);

        boolean waitingForAi = false;
        // Every addend keeps AGGREGATE_SCALE digits; only the total is rounded, so a paper whose
        // every question is fully correct totals exactly maxScore instead of drifting a cent.
        List<BigDecimal> scores = new ArrayList<>();
        List<QuestionReviewRecorder.ReviewEntry> reviewEntries = new ArrayList<>(rows.size());
        for (AttemptAnswer row : rows) {
            // CD-05 judged the exact submitted source: its verdict and score stand (spec 19.3),
            // so this row is never re-graded here.
            if (row.getGradedAt() != null && row.getScoreEarned() != null) {
                scores.add(AttemptScoring.contribution(
                        row.getWeightSnapshot(), totalWeight, maxScore, row.getScoreEarned()));
                continue;
            }
            JsonNode response = paperFactory.readResponse(row.getResponse());
            boolean empty = AnswerResponseValidator.isEmpty(response);
            Snapshots.DisplayQuestion display = empty ? null
                    : paperFactory.read(row.getDisplaySnapshot(), Snapshots.DisplayQuestion.class);
            String type = empty ? null : paperFactory.questionType(row, display);

            BigDecimal rawScore;
            if (empty || "CODE".equals(type)) {
                rawScore = BigDecimal.ZERO;
                row.setScoreEarned(rawScore);
                row.setIsCorrect(false);
                row.setGradingStatus(GRADING_AUTO);
            } else if (AttemptGrader.isRubricType(type)) {
                rawScore = null;
                row.setScoreEarned(null);
                row.setIsCorrect(null);
                row.setGradingStatus(GRADING_PENDING_AI);
                waitingForAi = true;
            } else {
                Snapshots.KeySnapshot key =
                        paperFactory.read(row.getKeySnapshot(), Snapshots.KeySnapshot.class);
                BigDecimal maxPoints = AttemptScoring.questionPointsExact(
                        row.getWeightSnapshot(), totalWeight, maxScore);
                AttemptGrader.Grade grade = AttemptGrader.grade(type, response, key, maxPoints);
                rawScore = grade.score();
                row.setScoreEarned(AttemptScoring.output(rawScore));
                row.setIsCorrect(grade.correct());
                row.setGradingStatus(GRADING_AUTO);
            }
            if (row.getIsCorrect() != null) {
                Map<Long, String> opts = (Boolean.FALSE.equals(row.getIsCorrect()) && !empty && display != null)
                        ? optionTextsFromDisplay(display) : null;
                reviewEntries.add(new QuestionReviewRecorder.ReviewEntry(
                        row.getQuestion(), row.getIsCorrect(), row.getResponse(), type, opts));
            }
            if (rawScore != null) {
                scores.add(rawScore);
            }
        }
        if (!reviewEntries.isEmpty()) {
            reviews.recordBatch(attempt.getUser().getUserId(), reviewEntries);
        }

        attempt.setTotalScore(AttemptScoring.output(AttemptScoring.sumScores(scores)));
        Instant storedTime = now.truncatedTo(ChronoUnit.MICROS);
        attempt.setSubmittedAt(storedTime);
        attempt.setSubmitTime(storedTime);
        attempt.setAutoSubmitted(isExpired(attempt, now));
        attempt.setStatus(waitingForAi ? STATUS_SUBMITTED : STATUS_COMPLETED);
        attempt.setCodeJudgingToken(null);
        attempt.setCodeJudgingUntil(null);
        if (paperCache != null) {
            paperCache.evict(attempt.getAttemptId());
        }
    }

    private AttemptResponses.Submitted submitted(ExamAttempt attempt, List<AttemptAnswer> rows) {
        Snapshots.ExamSnapshot exam = paperFactory.read(attempt.getExamSnapshot(), Snapshots.ExamSnapshot.class);
        BigDecimal maxScore = exam != null && exam.maxScore() != null
                ? exam.maxScore()
                : (attempt.getExam() != null && attempt.getExam().getMaxScore() != null
                        ? attempt.getExam().getMaxScore()
                        : BigDecimal.ZERO);
        BigDecimal totalWeight = BigDecimal.ZERO;
        BigDecimal pendingWeight = BigDecimal.ZERO;
        for (AttemptAnswer row : rows) {
            BigDecimal weight = row.getWeightSnapshot();
            if (weight == null || weight.signum() <= 0) {
                continue;
            }
            totalWeight = totalWeight.add(weight);
            if (row.getScoreEarned() == null) {
                pendingWeight = pendingWeight.add(weight);
            }
        }
        BigDecimal pendingPoints = AttemptScoring.output(
                AttemptScoring.pendingPoints(pendingWeight, totalWeight, maxScore));
        return new AttemptResponses.Submitted(
                attempt.getAttemptId(),
                attempt.getStatus(),
                AttemptScoring.output(attempt.getTotalScore()),
                pendingPoints,
                AttemptScoring.output(maxScore),
                attempt.getAutoSubmitted(),
                attempt.getSubmittedAt(),
                attempt.getTakeAs());
    }
}
