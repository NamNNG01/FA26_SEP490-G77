package com.examprep.services;

import com.examprep.dto.attempt.AttemptRequests;
import com.examprep.dto.attempt.AttemptResponses;
import com.examprep.dto.attempt.Snapshots;
import com.examprep.entities.AttemptAnswer;
import com.examprep.entities.ExamAttempt;
import com.examprep.exceptions.ForbiddenException;
import com.examprep.exceptions.ResourceConflictException;
import com.examprep.exceptions.ResourceNotFoundException;
import com.examprep.repositories.AttemptAnswerRepository;
import com.examprep.repositories.ExamAttemptRepository;
import com.examprep.util.MicroBatchExecutor;
import com.examprep.util.attempt.AnswerResponseValidator;
import com.examprep.util.attempt.AttemptJdbcSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * The transactional write path of the student attempt APIs: SA-03 (batch draft save) and SA-04
 * (submit). Both lock the attempt row first so a save and a submit of the same attempt can never
 * interleave (spec 6.4: "single transaction, lock attempt with FOR UPDATE").
 */
@Component
@RequiredArgsConstructor
public class AttemptWriter {

    private static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    private static final String TYPE_CODE = "CODE";

    private static final String PG_BATCH_AUTOSAVE_SQL = """
            WITH req_attempts AS (
                SELECT a_req.ord, a_req.attempt_id, a_req.expected_user_id
                FROM UNNEST(?::bigint[], ?::bigint[]) WITH ORDINALITY AS a_req(attempt_id, expected_user_id, ord)
            ),
            locked_attempts AS MATERIALIZED (
                SELECT a.attempt_id, a.user_id, a.status, a.deadline_at, a.mode, a.take_as, a.exam_id,
                       a.code_judging_until, e.duration_minutes
                FROM exam_attempts a
                JOIN req_attempts ra ON ra.attempt_id = a.attempt_id
                LEFT JOIN exams e ON e.exam_id = a.exam_id
                ORDER BY a.attempt_id
                FOR UPDATE OF a
            ),
            gate AS (
                SELECT la.attempt_id, la.user_id, la.status, la.deadline_at,
                       (la.deadline_at IS NOT NULL
                        AND la.deadline_at < (?::timestamptz AT TIME ZONE 'UTC')
                        AND (la.mode IS NULL OR la.mode NOT IN ('PRACTICE','SMART_PRACTICE','MATERIAL_QUIZ','REVIEW')
                             OR (la.mode = 'MATERIAL_QUIZ' AND COALESCE(la.take_as, '') = 'EXAM'))
                        AND (la.exam_id IS NULL OR la.duration_minutes IS NOT NULL)) AS is_expired,
                       (la.code_judging_until IS NOT NULL AND ?::timestamptz < la.code_judging_until) AS is_judging
                FROM locked_attempts la
            ),
            inp AS (
                SELECT u.attempt_id, u.qid, u.seq, u.resp, u.is_code
                FROM UNNEST(?::bigint[], ?::bigint[], ?::int[], ?::text[], ?::boolean[])
                     AS u(attempt_id, qid, seq, resp, is_code)
            ),
            pre AS MATERIALIZED (
                SELECT aa.attempt_answer_id, aa.attempt_id, aa.question_id,
                       COALESCE(aa.draft_seq, -1) AS draft_seq,
                       aa.is_locked, (aa.graded_at IS NOT NULL) AS is_graded,
                       inp.seq AS req_seq, inp.resp AS req_resp, inp.is_code
                FROM inp
                JOIN gate g ON g.attempt_id = inp.attempt_id
                JOIN req_attempts ra ON ra.attempt_id = g.attempt_id
                JOIN attempt_answers aa ON aa.attempt_id = inp.attempt_id AND aa.question_id = inp.qid
                WHERE g.user_id = ra.expected_user_id
                  AND g.status = 'IN_PROGRESS'
                  AND NOT g.is_expired
                  AND NOT g.is_judging
                -- After waiting on an attempt, lock and read the latest committed answer version.
                ORDER BY aa.attempt_id, aa.attempt_answer_id
                FOR UPDATE OF aa
            ),
            upd AS (
                UPDATE attempt_answers aa
                SET response = p.req_resp::jsonb,
                    draft_seq = p.req_seq
                FROM pre p
                WHERE aa.attempt_answer_id = p.attempt_answer_id
                  AND NOT p.is_locked
                  AND NOT (p.is_graded AND p.is_code)
                  AND p.req_seq > COALESCE(aa.draft_seq, -1)
                RETURNING aa.attempt_id, aa.question_id, aa.draft_seq
            )
            SELECT ra.ord,
                   (g.attempt_id IS NOT NULL) AS found,
                   g.user_id,
                   g.status,
                   g.deadline_at,
                   g.is_expired,
                   g.is_judging,
                   (SELECT COALESCE(json_agg(json_build_object(
                       'q', p.question_id,
                       'oldSeq', p.draft_seq,
                       'locked', p.is_locked,
                       'graded', p.is_graded
                   )), '[]'::json)::text
                   FROM pre p
                   WHERE p.attempt_id = ra.attempt_id) AS rows_json
            FROM req_attempts ra
            LEFT JOIN gate g ON g.attempt_id = ra.attempt_id
            ORDER BY ra.ord
            """;

    private final ExamAttemptRepository attempts;
    private final AttemptAnswerRepository answers;
    private final AttemptPaperFactory paperFactory;
    private final AttemptAutoSubmitter autoSubmitter;
    private final CodeAnswerJudge judge;
    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager transactionManager;
    private final AttemptPaperCache paperCache;
    private final ObjectMapper objectMapper;

    private volatile Boolean postgresDetected;
    private volatile MicroBatchExecutor<AutosaveItem, Optional<AttemptResponses.DraftSaved>> autosaveBatcher;

    /** One normalized draft entry of either request body. */
    record Entry(Long questionId, Integer seq, JsonNode response) {
    }

    private record ValidatedEntry(
            Entry entry,
            boolean validCandidate,
            boolean isCode,
            String responseJson,
            String rejectReason,
            String rejectDetail
    ) {
    }

    private record Candidate(Long questionId, Integer seq, String responseJson, boolean isCode) {
    }

    private record AutosaveItem(
            Long userId,
            Long attemptId,
            List<ValidatedEntry> validatedEntries,
            Map<Long, Candidate> bestCandidates,
            CompletableFuture<Optional<AttemptResponses.DraftSaved>> future
    ) implements MicroBatchExecutor.Item<Optional<AttemptResponses.DraftSaved>> {
    }

    /**
     * SA-03. Locks the attempt, validates every entry against its frozen display snapshot and
     * stores the ones that are newer than what is already saved.
     *
     * @return the per-entry outcome, or <strong>empty when the deadline had already passed</strong>:
     * in that case the caller closes the attempt before returning {@code 410 ATTEMPT_EXPIRED}.
     */
    public Optional<AttemptResponses.DraftSaved> saveDrafts(Long userId, Long attemptId, AttemptRequests.DraftSave body) {
        if (isPostgreSql() && !TransactionSynchronizationManager.isActualTransactionActive()) {
            return saveDraftsPostgres(userId, attemptId, body);
        }
        return saveDraftsStandard(userId, attemptId, body);
    }

    private Optional<AttemptResponses.DraftSaved> saveDraftsStandard(Long userId, Long attemptId, AttemptRequests.DraftSave body) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        return tx.execute(status -> {
            ExamAttempt attempt = lockedOwnedAttempt(userId, attemptId);
            if (!STATUS_IN_PROGRESS.equals(attempt.getStatus())) {
                throw new ResourceConflictException("Attempt has already been submitted");
            }
            Instant now = Instant.now();
            if (autoSubmitter.isExpired(attempt, now)) {
                return Optional.empty();
            }
            if (autoSubmitter.codeJudgingInProgress(attempt, now)) {
                throw new ResourceConflictException("Code judging is already in progress");
            }

            List<Entry> entries = entries(body);
            List<Long> ids = entries.stream().map(Entry::questionId).filter(Objects::nonNull).distinct().toList();
            List<AttemptAnswer> rows = ids.isEmpty() ? List.of() : answers.findDraftRows(attemptId, ids);
            List<AttemptResponses.Saved> saved = new ArrayList<>();
            List<AttemptResponses.Rejected> rejected = new ArrayList<>();
            apply(rows, entries, saved, rejected);
            return Optional.of(new AttemptResponses.DraftSaved(
                    List.copyOf(saved), List.copyOf(rejected), attempt.getDeadlineAt()));
        });
    }

    private Optional<AttemptResponses.DraftSaved> saveDraftsPostgres(Long userId, Long attemptId, AttemptRequests.DraftSave body) {
        AttemptPaperCache.PaperMeta meta = paperCache.getOrLoad(attemptId, () -> loadPaperMeta(attemptId));
        Map<Long, AttemptPaperCache.CachedQuestion> byQuestion = meta == null ? Map.of() : meta.byQuestionId();

        List<Entry> entries = entries(body);
        List<ValidatedEntry> validated = new ArrayList<>(entries.size());
        Map<Long, Candidate> bestCandidates = new LinkedHashMap<>();

        for (Entry entry : entries) {
            if (entry.questionId() == null) {
                continue;
            }
            AttemptPaperCache.CachedQuestion question = byQuestion.get(entry.questionId());
            if (question == null) {
                validated.add(new ValidatedEntry(entry, false, false, null,
                        AttemptResponses.REASON_NOT_IN_ATTEMPT, "Question is not part of this attempt"));
                continue;
            }
            String type = question.questionType();
            boolean isCode = TYPE_CODE.equals(type);
            Optional<String> error = AnswerResponseValidator.validate(type, entry.response(), question.display());
            if (error.isEmpty() && isCode && entry.response() != null && entry.response().hasNonNull("language")) {
                String expectedLang = question.defaultCodeLanguage();
                if (expectedLang != null && !expectedLang.equals(entry.response().get("language").textValue())) {
                    error = Optional.of("This question does not allow the language "
                            + entry.response().get("language").asText());
                }
            }
            if (error.isPresent()) {
                validated.add(new ValidatedEntry(entry, false, isCode, null,
                        AttemptResponses.REASON_INVALID_RESPONSE, error.get()));
                continue;
            }
            if (entry.seq() == null || entry.seq() < 0) {
                validated.add(new ValidatedEntry(entry, false, isCode, null,
                        AttemptResponses.REASON_INVALID_RESPONSE, "seq must be >= 0"));
                continue;
            }
            String responseJson = isCode
                    ? codeResponse(entry.questionId(), entry.response(), question.defaultCodeLanguage())
                    : store(entry.response());
            validated.add(new ValidatedEntry(entry, true, isCode, responseJson, null, null));
            bestCandidates.merge(entry.questionId(),
                    new Candidate(entry.questionId(), entry.seq(), responseJson, isCode),
                    (existing, incoming) -> incoming.seq() > existing.seq() ? incoming : existing);
        }

        AutosaveItem item = new AutosaveItem(userId, attemptId, validated, bestCandidates, new CompletableFuture<>());
        return batcher().execute(item);
    }

    private AttemptPaperCache.PaperMeta loadPaperMeta(Long attemptId) {
        Map<Long, AttemptPaperCache.CachedQuestion> byQuestion = new HashMap<>();
        jdbc.query("""
                SELECT aa.question_id, aa.display_snapshot, q.question_type, cqc.allowed_languages
                FROM attempt_answers aa
                JOIN questions q ON q.question_id = aa.question_id
                LEFT JOIN code_question_configs cqc ON cqc.question_id = aa.question_id AND q.question_type = 'CODE'
                WHERE aa.attempt_id = ?
                """,
                rs -> {
                    long qId = rs.getLong("question_id");
                    Snapshots.DisplayQuestion display = paperFactory.read(
                            rs.getString("display_snapshot"), Snapshots.DisplayQuestion.class);
                    String type = display != null && display.questionType() != null
                            ? display.questionType() : rs.getString("question_type");
                    String defaultLang = TYPE_CODE.equals(type)
                            ? judge.languageFromAllowedJson(rs.getString("allowed_languages"))
                            : null;
                    byQuestion.put(qId, new AttemptPaperCache.CachedQuestion(qId, type, display, defaultLang));
                },
                attemptId);
        return byQuestion.isEmpty() ? null : new AttemptPaperCache.PaperMeta(Map.copyOf(byQuestion));
    }

    private void executeAutosaveBatch(List<AutosaveItem> batch) {
        int n = batch.size();
        Long[] attemptIds = new Long[n];
        Long[] userIds = new Long[n];
        int totalCandidates = 0;
        for (int i = 0; i < n; i++) {
            AutosaveItem item = batch.get(i);
            attemptIds[i] = item.attemptId();
            userIds[i] = item.userId();
            totalCandidates += item.bestCandidates().size();
        }

        Long[] ansAttemptIds = new Long[totalCandidates];
        Long[] qids = new Long[totalCandidates];
        Integer[] seqs = new Integer[totalCandidates];
        String[] resps = new String[totalCandidates];
        Boolean[] isCodes = new Boolean[totalCandidates];
        int idx = 0;
        for (AutosaveItem item : batch) {
            for (Candidate c : item.bestCandidates().values()) {
                ansAttemptIds[idx] = item.attemptId();
                qids[idx] = c.questionId();
                seqs[idx] = c.seq();
                resps[idx] = c.responseJson();
                isCodes[idx] = c.isCode();
                idx++;
            }
        }

        Instant now = Instant.now();
        String cutoffIso = now.minusSeconds(AttemptAutoSubmitter.EXPIRY_GRACE_SECONDS).toString();
        String nowIso = now.toString();

        jdbc.execute((Connection conn) -> {
            Array attemptIdArr = conn.createArrayOf("bigint", attemptIds);
            Array userIdArr = conn.createArrayOf("bigint", userIds);
            Array ansAttemptIdArr = conn.createArrayOf("bigint", ansAttemptIds);
            Array qidArr = conn.createArrayOf("bigint", qids);
            Array seqArr = conn.createArrayOf("integer", seqs);
            Array respArr = conn.createArrayOf("text", resps);
            Array isCodeArr = conn.createArrayOf("boolean", isCodes);

            try (PreparedStatement ps = conn.prepareStatement(PG_BATCH_AUTOSAVE_SQL)) {
                ps.setArray(1, attemptIdArr);
                ps.setArray(2, userIdArr);
                ps.setString(3, cutoffIso);
                ps.setString(4, nowIso);
                ps.setArray(5, ansAttemptIdArr);
                ps.setArray(6, qidArr);
                ps.setArray(7, seqArr);
                ps.setArray(8, respArr);
                ps.setArray(9, isCodeArr);

                try (ResultSet rs = ps.executeQuery()) {
                    Calendar utcCal = AttemptJdbcSupport.utcCalendar();
                    while (rs.next()) {
                        int ord = rs.getInt("ord") - 1;
                        AutosaveItem item = batch.get(ord);
                        completeAutosaveItem(item, rs, utcCal);
                    }
                }
            } finally {
                AttemptJdbcSupport.freeArrays(attemptIdArr, userIdArr, ansAttemptIdArr, qidArr, seqArr, respArr, isCodeArr);
            }
            return null;
        });
    }

    private void completeAutosaveItem(AutosaveItem item, ResultSet rs, Calendar utcCal) throws SQLException {
        if (!rs.getBoolean("found")) {
            item.future().completeExceptionally(new ResourceNotFoundException("Attempt not found"));
            return;
        }
        long dbUserId = rs.getLong("user_id");
        if (!Objects.equals(dbUserId, item.userId())) {
            item.future().completeExceptionally(new ForbiddenException("Attempt belongs to another student"));
            return;
        }
        String status = rs.getString("status");
        if (!STATUS_IN_PROGRESS.equals(status)) {
            item.future().completeExceptionally(new ResourceConflictException("Attempt has already been submitted"));
            return;
        }
        if (rs.getBoolean("is_expired")) {
            item.future().complete(Optional.empty());
            return;
        }
        if (rs.getBoolean("is_judging")) {
            item.future().completeExceptionally(new ResourceConflictException("Code judging is already in progress"));
            return;
        }

        Timestamp deadlineTs = rs.getTimestamp("deadline_at", utcCal);
        Instant deadlineAt = deadlineTs == null ? null : deadlineTs.toInstant();
        Map<Long, DbAnswerState> dbStates = parseRowStates(rs.getString("rows_json"));

        List<AttemptResponses.Saved> saved = new ArrayList<>();
        List<AttemptResponses.Rejected> rejected = new ArrayList<>();
        Map<Long, Integer> runningSeq = new HashMap<>();

        for (ValidatedEntry ve : item.validatedEntries()) {
            Entry entry = ve.entry();
            Long qId = entry.questionId();
            if (!ve.validCandidate()) {
                rejected.add(new AttemptResponses.Rejected(qId, ve.rejectReason(), ve.rejectDetail()));
                continue;
            }
            DbAnswerState state = dbStates.get(qId);
            if (state == null) {
                rejected.add(new AttemptResponses.Rejected(
                        qId, AttemptResponses.REASON_NOT_IN_ATTEMPT, "Question is not part of this attempt"));
                continue;
            }
            if (state.graded() && ve.isCode()) {
                rejected.add(new AttemptResponses.Rejected(
                        qId, AttemptResponses.REASON_ALREADY_GRADED, "Coding answers are final once judged"));
                continue;
            }
            if (state.locked()) {
                rejected.add(new AttemptResponses.Rejected(
                        qId, AttemptResponses.REASON_LOCKED, "Question answer is locked"));
                continue;
            }
            int current = runningSeq.computeIfAbsent(qId, k -> state.oldSeq());
            if (current >= entry.seq()) {
                saved.add(new AttemptResponses.Saved(qId, current));
            } else {
                runningSeq.put(qId, entry.seq());
                saved.add(new AttemptResponses.Saved(qId, entry.seq()));
            }
        }
        item.future().complete(Optional.of(new AttemptResponses.DraftSaved(
                List.copyOf(saved), List.copyOf(rejected), deadlineAt)));
    }

    private record DbAnswerState(int oldSeq, boolean locked, boolean graded) {
    }

    private Map<Long, DbAnswerState> parseRowStates(String jsonText) {
        Map<Long, DbAnswerState> map = new HashMap<>();
        if (jsonText == null || jsonText.isBlank()) {
            return map;
        }
        try {
            JsonNode arr = objectMapper.readTree(jsonText);
            if (arr != null && arr.isArray()) {
                for (JsonNode node : arr) {
                    long qId = node.path("q").asLong();
                    int oldSeq = node.path("oldSeq").asInt(-1);
                    boolean locked = node.path("locked").asBoolean(false);
                    boolean graded = node.path("graded").asBoolean(false);
                    map.put(qId, new DbAnswerState(oldSeq, locked, graded));
                }
            }
        } catch (Exception ignored) {
            // Fall through with empty map
        }
        return map;
    }

    private MicroBatchExecutor<AutosaveItem, Optional<AttemptResponses.DraftSaved>> batcher() {
        MicroBatchExecutor<AutosaveItem, Optional<AttemptResponses.DraftSaved>> existing = autosaveBatcher;
        if (existing == null) {
            synchronized (this) {
                if (autosaveBatcher == null) {
                    autosaveBatcher = new MicroBatchExecutor<>(
                            24, 6, AutosaveItem::attemptId, null, this::executeAutosaveBatch);
                }
                existing = autosaveBatcher;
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

    /**
     * SA-04. Already submitted → the current result is returned without grading again (spec 6.4
     * rule 1). Otherwise the optional answers are applied like SA-03, every answer is graded and
     * the attempt is closed.
     *
     * <p>Past {@code deadlineAt + 5s} the answers carried by the request are <em>not</em> applied:
     * only what was saved as a draft in time counts (spec 6.3 — a late submit still answers with
     * the graded result, marked {@code autoSubmitted}, but it must never award points for answers
     * that arrived after the deadline).</p>
     */
    public AttemptResponses.Submitted submit(Long userId, Long attemptId, AttemptRequests.Submit body) {
        List<Entry> entries = submitEntries(body);
        return autoSubmitter.submit(attemptId, userId, Instant.now(), body,
                entries.isEmpty() ? null : rows -> apply(rows, entries, null, null));
    }

    private ExamAttempt lockedOwnedAttempt(Long userId, Long attemptId) {
        ExamAttempt attempt = attempts.lockById(attemptId)
                .orElseThrow(() -> new ResourceNotFoundException("Attempt not found"));
        if (!Objects.equals(attempt.getUser().getUserId(), userId)) {
            throw new ForbiddenException("Attempt belongs to another student");
        }
        return attempt;
    }

    /**
     * Applies draft entries to the loaded rows. Outcomes are collected only when the caller wants
     * them (SA-03); SA-04 passes {@code null} and silently ignores unknown or malformed entries.
     */
    void apply(List<AttemptAnswer> rows,
               List<Entry> entries,
               List<AttemptResponses.Saved> savedOut,
               List<AttemptResponses.Rejected> rejectedOut) {
        Map<Long, AttemptAnswer> byQuestion = new HashMap<>();
        for (AttemptAnswer row : rows) {
            byQuestion.put(row.getQuestion().getQuestionId(), row);
        }
        for (Entry entry : entries) {
            if (entry.questionId() == null) {
                continue;
            }
            AttemptAnswer row = byQuestion.get(entry.questionId());
            if (row == null) {
                reject(rejectedOut, entry.questionId(),
                        AttemptResponses.REASON_NOT_IN_ATTEMPT, "Question is not part of this attempt");
                continue;
            }
            // CD-05 judged the exact submitted source; a later SA-03 draft must not detach it.
            Snapshots.DisplayQuestion display =
                    paperFactory.read(row.getDisplaySnapshot(), Snapshots.DisplayQuestion.class);
            String type = paperFactory.questionType(row, display);
            if (row.getGradedAt() != null && TYPE_CODE.equals(type)) {
                reject(rejectedOut, entry.questionId(), AttemptResponses.REASON_ALREADY_GRADED,
                        "Coding answers are final once judged");
                continue;
            }
            if (Boolean.TRUE.equals(row.getIsLocked())) {
                reject(rejectedOut, entry.questionId(), AttemptResponses.REASON_LOCKED,
                        "Question answer is locked");
                continue;
            }
            Optional<String> error = AnswerResponseValidator.validate(type, entry.response(), display);
            if (error.isEmpty() && TYPE_CODE.equals(type)) {
                error = judge.draftLanguageError(entry.questionId(), entry.response());
            }
            if (error.isPresent()) {
                reject(rejectedOut, entry.questionId(),
                        AttemptResponses.REASON_INVALID_RESPONSE, error.get());
                continue;
            }
            if (savedOut != null && (entry.seq() == null || entry.seq() < 0)) {
                reject(rejectedOut, entry.questionId(),
                        AttemptResponses.REASON_INVALID_RESPONSE, "seq must be >= 0");
                continue;
            }
            Integer current = row.getDraftSeq();
            if (entry.seq() != null && current != null && current >= entry.seq()) {
                // Older or equal sequence: ignore, report the draft that is actually stored.
                if (savedOut != null) {
                    savedOut.add(new AttemptResponses.Saved(entry.questionId(), current));
                }
                continue;
            }
            if (TYPE_CODE.equals(type)) {
                row.setResponse(codeResponse(entry.questionId(), entry.response(), null));
            } else {
                row.setResponse(store(entry.response()));
            }
            if (entry.seq() != null) {
                row.setDraftSeq(entry.seq());
            }
            if (savedOut != null) {
                savedOut.add(new AttemptResponses.Saved(entry.questionId(), row.getDraftSeq()));
            }
        }
    }

    private String codeResponse(Long questionId, JsonNode response, String cachedDefaultLang) {
        if (response == null || response.path("text").asText("").isBlank()) {
            return null;
        }
        if (response.hasNonNull("language")) {
            return store(response);
        }
        com.fasterxml.jackson.databind.node.ObjectNode code = response.deepCopy();
        code.put("language", cachedDefaultLang != null ? cachedDefaultLang : judge.language(questionId));
        return store(code);
    }

    private void reject(List<AttemptResponses.Rejected> out, Long questionId, String reason, String detail) {
        if (out != null) {
            out.add(new AttemptResponses.Rejected(questionId, reason, detail));
        }
    }

    /** Empty payloads (and a missing payload) mean "no answer": the column goes back to null. */
    String store(JsonNode response) {
        if (AnswerResponseValidator.isEmpty(response)) {
            return null;
        }
        return paperFactory.writeResponse(response);
    }

    private List<Entry> entries(AttemptRequests.DraftSave body) {
        List<Entry> entries = new ArrayList<>();
        if (body != null && body.answers() != null) {
            for (AttemptRequests.DraftSave.Draft draft : body.answers()) {
                if (draft != null) {
                    entries.add(new Entry(draft.questionId(), draft.seq(), draft.response()));
                }
            }
        }
        return entries;
    }

    private List<Entry> submitEntries(AttemptRequests.Submit body) {
        List<Entry> entries = new ArrayList<>();
        if (body != null && body.answers() != null) {
            for (AttemptRequests.Submit.Draft draft : body.answers()) {
                if (draft != null) {
                    entries.add(new Entry(draft.questionId(), draft.seq(), draft.response()));
                }
            }
        }
        return entries;
    }
}
