package com.examprep.services;

import com.examprep.dto.PageResponse;
import com.examprep.dto.attempt.AttemptRequests;
import com.examprep.dto.attempt.AttemptResponses;
import com.examprep.dto.attempt.Snapshots;
import com.examprep.entities.AnswerOption;
import com.examprep.entities.AttemptAnswer;
import com.examprep.entities.Course;
import com.examprep.entities.Exam;
import com.examprep.entities.ExamAttempt;
import com.examprep.entities.Question;
import com.examprep.entities.User;
import com.examprep.exceptions.BadRequestException;
import com.examprep.exceptions.BaseException;
import com.examprep.exceptions.ForbiddenException;
import com.examprep.exceptions.ResourceConflictException;
import com.examprep.repositories.AttemptAnswerRepository;
import com.examprep.repositories.AttemptStartKeyRepository;
import com.examprep.repositories.EnrollmentRepository;
import com.examprep.repositories.ExamAttemptRepository;
import com.examprep.repositories.ExamRepository;
import com.examprep.repositories.QuestionRepository;
import com.examprep.repositories.QuizGenerationJobRepository;
import com.examprep.repositories.UserRepository;
import com.examprep.util.attempt.AttemptShuffler;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class StudentAttemptServiceTest {

    @Mock private ExamRepository examRepository;
    @Mock private UserRepository userRepository;
    @Mock private EnrollmentRepository enrollmentRepository;
    @Mock private ExamAttemptRepository attemptRepository;
    @Mock private AttemptAnswerRepository answerRepository;
    @Mock private AttemptStartKeyRepository startKeyRepository;
    @Mock private QuestionRepository questionRepository;
    @Mock private QuizGenerationJobRepository quizJobRepository;
    @Mock private AttemptPaperFactory paperFactory;
    @Mock private AttemptAutoSubmitter autoSubmitter;
    @Mock private AttemptWriter writer;
    @Mock private CodeAnswerJudge codeJudge;
    @Mock private PlatformTransactionManager transactionManager;
    @Mock private EntityManager entityManager;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private StudentAttemptServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new StudentAttemptServiceImpl(
                examRepository, userRepository, enrollmentRepository, attemptRepository,
                answerRepository, startKeyRepository, questionRepository, quizJobRepository,
                paperFactory, autoSubmitter, writer, objectMapper, codeJudge,
                transactionManager, entityManager
        );
    }

    @Test
    @DisplayName("[Normal] start - creates new attempt and freezes paper snapshots for enrolled student")
    void start_whenPublishedAndEnrolled_shouldCreateAttemptAndReturnSession() {
        // Arrange
        User student = User.builder().userId(100L).build();
        Course course = Course.builder().courseId(2L).build();
        Exam exam = Exam.builder()
                .examId(5L).course(course).title("Midterm").durationMinutes(45)
                .maxScore(BigDecimal.TEN).mode(Exam.MODE_EXAM).status("PUBLISHED").build();
        Question q = Question.builder().questionId(20L).questionType("SINGLE_CHOICE").scoringVersion(1).build();
        AnswerOption opt = AnswerOption.builder().optionId(1L).optionText("A").isCorrect(true).build();
        AttemptPaperFactory.Paper paper = new AttemptPaperFactory.Paper(
                List.of(new AttemptPaperFactory.Item(q, BigDecimal.ONE)), 123L
        );
        Snapshots.KeySnapshot keySnap = new Snapshots.KeySnapshot(List.of(1L), null, null, null, null, null);
        Snapshots.DisplayQuestion displaySnap = new Snapshots.DisplayQuestion(
                20L, 1, "SINGLE_CHOICE", "Q1", List.of(new Snapshots.DisplayOption(1L, "A")), null, null, null
        );

        when(examRepository.findById(5L)).thenReturn(Optional.of(exam));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(2L, 100L, "ACTIVE")).thenReturn(true);
        when(userRepository.findForUpdate(100L)).thenReturn(Optional.of(student));
        when(attemptRepository.findActiveAttemptId(5L, 100L)).thenReturn(Optional.empty());
        when(paperFactory.resolve(eq(exam), any(AttemptShuffler.class), anyLong())).thenReturn(paper);
        when(paperFactory.optionsOf(List.of(q))).thenReturn(Map.of(20L, List.of(opt)));
        when(paperFactory.groupsOf(List.of(q))).thenReturn(Map.of());
        when(paperFactory.key(q, List.of(opt))).thenReturn(keySnap);
        when(paperFactory.display(eq(q), eq(keySnap), eq(List.of(opt)), eq(1), any(), isNull())).thenReturn(displaySnap);
        when(paperFactory.write(any())).thenReturn("{}");
        when(paperFactory.read("{}", Snapshots.ExamSnapshot.class)).thenReturn(null);
        when(paperFactory.read("{}", Snapshots.DisplayQuestion.class)).thenReturn(displaySnap);
        when(attemptRepository.save(any(ExamAttempt.class))).thenAnswer(inv -> {
            ExamAttempt a = inv.getArgument(0);
            a.setAttemptId(77L);
            return a;
        });

        // Act
        AttemptResponses.Session session = service.start(100L, 5L, null);

        // Assert
        assertEquals(77L, session.attemptId());
        assertEquals("Midterm", session.title());
        assertEquals(1, session.questions().size());
        verify(answerRepository, times(1)).saveAll(anyList());
    }

    @Test
    @DisplayName("[Abnormal] start - rejects unenrolled student and unpublished exam")
    void start_whenUnenrolledOrUnpublished_shouldThrow() {
        // Unenrolled
        Course course = Course.builder().courseId(2L).build();
        Exam exam = Exam.builder().examId(5L).course(course).mode(Exam.MODE_EXAM).status("PUBLISHED").build();
        when(examRepository.findById(5L)).thenReturn(Optional.of(exam));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(2L, 100L, "ACTIVE")).thenReturn(false);
        assertThrows(ForbiddenException.class, () -> service.start(100L, 5L, null));

        // Unpublished DRAFT exam
        Exam draft = Exam.builder().examId(6L).course(course).mode(Exam.MODE_EXAM).status("DRAFT").build();
        when(examRepository.findById(6L)).thenReturn(Optional.of(draft));
        when(userRepository.findForUpdate(100L)).thenReturn(Optional.of(User.builder().userId(100L).build()));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(2L, 100L, "ACTIVE")).thenReturn(true);
        assertThrows(ResourceConflictException.class, () -> service.start(100L, 6L, null));
    }

    @Test
    @DisplayName("[Normal] get - returns frozen paper session for IN_PROGRESS attempt")
    void get_whenInProgress_shouldReturnSession() {
        // Arrange
        User student = User.builder().userId(100L).build();
        Exam exam = Exam.builder().examId(5L).title("Midterm").durationMinutes(45).maxScore(BigDecimal.TEN).build();
        ExamAttempt attempt = ExamAttempt.builder()
                .attemptId(1L).user(student).exam(exam).status("IN_PROGRESS")
                .examSnapshot("{}").startTime(Instant.now()).deadlineAt(Instant.now().plusSeconds(1800)).build();
        AttemptAnswer row = AttemptAnswer.builder()
                .attemptAnswerId(11L).attempt(attempt).question(Question.builder().questionId(20L).build())
                .displaySnapshot("{}").weightSnapshot(BigDecimal.ONE).build();
        Snapshots.DisplayQuestion display = new Snapshots.DisplayQuestion(
                20L, 1, "SINGLE_CHOICE", "Q1", List.of(), null, null, null
        );

        when(attemptRepository.findById(1L)).thenReturn(Optional.of(attempt));
        when(answerRepository.findByAttemptIdOrdered(1L)).thenReturn(List.of(row));
        when(paperFactory.read("{}", Snapshots.ExamSnapshot.class)).thenReturn(null);
        when(paperFactory.read("{}", Snapshots.DisplayQuestion.class)).thenReturn(display);

        // Act
        AttemptResponses.Session session = service.get(100L, 1L);

        // Assert
        assertEquals(1L, session.attemptId());
        assertEquals("Midterm", session.title());
        assertEquals(1, session.questions().size());
    }

    @Test
    @DisplayName("[Normal] saveDrafts - delegates to AttemptWriter and closes expired attempt when empty")
    void saveDrafts_whenActiveOrExpired_shouldSaveOrCloseExpired() {
        // Active save
        AttemptRequests.DraftSave body = new AttemptRequests.DraftSave(List.of());
        AttemptResponses.DraftSaved saved = new AttemptResponses.DraftSaved(List.of(), List.of(), Instant.now());
        when(writer.saveDrafts(100L, 1L, body)).thenReturn(Optional.of(saved));
        assertEquals(saved, service.saveDrafts(100L, 1L, body));

        // Expired -> autoSubmitter.closeExpired + throws ATTEMPT_EXPIRED
        when(writer.saveDrafts(100L, 2L, body)).thenReturn(Optional.empty());
        assertThrows(BaseException.class, () -> service.saveDrafts(100L, 2L, body));
        verify(autoSubmitter, times(1)).closeExpired(eq(2L), eq(100L), any());
    }

    @Test
    @DisplayName("[Normal] submit - delegates submission to AttemptWriter")
    void submit_whenCalled_shouldDelegateToAttemptWriter() {
        // Arrange
        AttemptRequests.Submit body = new AttemptRequests.Submit(List.of());
        AttemptResponses.Submitted expected = new AttemptResponses.Submitted(
                1L, "SUBMITTED", new BigDecimal("8.00"), BigDecimal.ZERO, BigDecimal.TEN, false, Instant.now(), null
        );
        when(writer.submit(100L, 1L, body)).thenReturn(expected);

        // Act
        AttemptResponses.Submitted actual = service.submit(100L, 1L, body);

        // Assert
        assertEquals(new BigDecimal("8.00"), actual.totalScore());
        assertEquals("SUBMITTED", actual.status());
    }

    @Test
    @DisplayName("[Normal] result - returns graded Result when SUBMITTED and throws when IN_PROGRESS")
    void result_whenSubmittedOrInProgress_shouldReturnResultOrThrow() {
        // IN_PROGRESS throws
        User student = User.builder().userId(100L).build();
        ExamAttempt inProgress = ExamAttempt.builder().attemptId(1L).user(student).status("IN_PROGRESS").build();
        when(attemptRepository.findById(1L)).thenReturn(Optional.of(inProgress));
        assertThrows(BaseException.class, () -> service.result(100L, 1L));

        // SUBMITTED returns Result
        Exam exam = Exam.builder().examId(5L).title("Midterm").maxScore(BigDecimal.TEN).build();
        ExamAttempt submitted = ExamAttempt.builder()
                .attemptId(2L).user(student).exam(exam).status("SUBMITTED")
                .totalScore(new BigDecimal("10.00")).autoSubmitted(false).submittedAt(Instant.now())
                .mode(Exam.MODE_EXAM).examSnapshot("{}").build();
        Question q = Question.builder().questionId(20L).questionType("SINGLE_CHOICE").scoringVersion(1).build();
        AttemptAnswer row = AttemptAnswer.builder()
                .attemptAnswerId(12L).attempt(submitted).question(q)
                .displaySnapshot("{}").keySnapshot("{}").weightSnapshot(BigDecimal.ONE)
                .scoreEarned(BigDecimal.ONE).isCorrect(true).gradingStatus("AUTO").questionVersion(1).build();
        Snapshots.DisplayQuestion display = new Snapshots.DisplayQuestion(
                20L, 1, "SINGLE_CHOICE", "Q1", List.of(new Snapshots.DisplayOption(1L, "A")), null, null, null
        );
        Snapshots.KeySnapshot key = new Snapshots.KeySnapshot(List.of(1L), null, null, null, null, null);

        when(attemptRepository.findById(2L)).thenReturn(Optional.of(submitted));
        when(answerRepository.findByAttemptIdOrdered(2L)).thenReturn(List.of(row));
        when(paperFactory.read("{}", Snapshots.ExamSnapshot.class)).thenReturn(null);
        when(paperFactory.read("{}", Snapshots.DisplayQuestion.class)).thenReturn(display);
        when(paperFactory.read("{}", Snapshots.KeySnapshot.class)).thenReturn(key);

        AttemptResponses.Result res = service.result(100L, 2L);
        assertEquals(2L, res.attemptId());
        assertEquals(new BigDecimal("10.00"), res.totalScore());
        assertEquals(1, res.questions().size());
    }

    @Test
    @DisplayName("[Normal] checkAnswer - checks PRACTICE MCQ answer immediately and rejects EXAM mode")
    void checkAnswer_whenPracticeOrExamMode_shouldGradeOrThrow() throws Exception {
        // EXAM mode throws NOT_A_PRACTICE_EXAM
        User student = User.builder().userId(100L).build();
        ExamAttempt examAttempt = ExamAttempt.builder()
                .attemptId(1L).user(student).status("IN_PROGRESS").mode(Exam.MODE_EXAM).build();
        when(attemptRepository.lockById(1L)).thenReturn(Optional.of(examAttempt));
        when(autoSubmitter.isExpired(eq(examAttempt), any())).thenReturn(false);
        assertThrows(BaseException.class, () -> service.checkAnswer(100L, 1L, 20L, null));

        // PRACTICE mode grades & locks
        ExamAttempt practiceAttempt = ExamAttempt.builder()
                .attemptId(2L).user(student).status("IN_PROGRESS").mode("PRACTICE").build();
        Question q = Question.builder().questionId(20L).questionType("SINGLE_CHOICE").aiExplanation("Good").aiExplanationSource("MANAGER").build();
        AttemptAnswer row = AttemptAnswer.builder()
                .attemptAnswerId(12L).attempt(practiceAttempt).question(q)
                .displaySnapshot("{}").keySnapshot("{}").weightSnapshot(BigDecimal.ONE)
                .questionVersion(1).isLocked(false).build();
        Snapshots.DisplayQuestion display = new Snapshots.DisplayQuestion(
                20L, 1, "SINGLE_CHOICE", "Q1", List.of(new Snapshots.DisplayOption(1L, "A")), null, null, null
        );
        Snapshots.KeySnapshot key = new Snapshots.KeySnapshot(List.of(1L), null, null, null, null, null);

        when(attemptRepository.lockById(2L)).thenReturn(Optional.of(practiceAttempt));
        when(autoSubmitter.isExpired(eq(practiceAttempt), any())).thenReturn(false);
        when(answerRepository.findByAttemptIdAndQuestionId(2L, 20L)).thenReturn(Optional.of(row));
        when(paperFactory.read("{}", Snapshots.DisplayQuestion.class)).thenReturn(display);
        when(paperFactory.questionType(row, display)).thenReturn("SINGLE_CHOICE");
        when(paperFactory.read("{}", Snapshots.KeySnapshot.class)).thenReturn(key);
        when(paperFactory.writeResponse(any())).thenReturn("{\"selectedOptionIds\":[1]}");

        AttemptRequests.Check body = new AttemptRequests.Check(objectMapper.readTree("{\"selectedOptionIds\":[1]}"));
        AttemptResponses.CheckResult result = service.checkAnswer(100L, 2L, 20L, body);

        assertTrue(result.isCorrect());
        assertTrue(row.getIsLocked());
        verify(answerRepository, times(1)).save(row);
    }

    @Test
    @DisplayName("[Normal] history - returns paged attempt history and rejects invalid pagination")
    void history_whenEnrolled_shouldReturnPageAndValidateBounds() {
        // Invalid pagination
        assertThrows(BadRequestException.class, () -> service.history(100L, 5L, -1, 10));
        assertThrows(BadRequestException.class, () -> service.history(100L, 5L, 0, 101));

        // Valid empty page
        Course course = Course.builder().courseId(2L).build();
        Exam exam = Exam.builder().examId(5L).course(course).mode(Exam.MODE_EXAM).build();
        when(examRepository.findById(5L)).thenReturn(Optional.of(exam));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(2L, 100L, "ACTIVE")).thenReturn(true);
        when(attemptRepository.findByUserUserIdAndExamExamIdOrderByStartTimeDescAttemptIdDesc(
                eq(100L), eq(5L), any(Pageable.class))).thenReturn(new PageImpl<>(List.of()));

        PageResponse<AttemptResponses.HistoryItem> page = service.history(100L, 5L, 0, 10);
        assertTrue(page.getContent().isEmpty());
    }

    @Test
    @DisplayName("[Normal] cancel - deletes IN_PROGRESS attempt and rejects submitted attempt")
    void cancel_whenInProgressOrSubmitted_shouldDeleteOrThrow() {
        // Arrange
        User student = User.builder().userId(100L).build();
        ExamAttempt inProgress = ExamAttempt.builder().attemptId(1L).user(student).status("IN_PROGRESS").build();
        when(attemptRepository.lockById(1L)).thenReturn(Optional.of(inProgress));

        // Act
        AttemptResponses.Cancelled cancelled = service.cancel(100L, 1L);

        // Assert
        assertEquals(1L, cancelled.attemptId());
        verify(attemptRepository, times(1)).delete(inProgress);

        // Submitted throws
        ExamAttempt submitted = ExamAttempt.builder().attemptId(2L).user(student).status("SUBMITTED").build();
        when(attemptRepository.lockById(2L)).thenReturn(Optional.of(submitted));
        assertThrows(ResourceConflictException.class, () -> service.cancel(100L, 2L));
    }

    @Test
    @DisplayName("[Normal] acknowledgeReview - deletes review attempt answers and start keys")
    void acknowledgeReview_whenOwnedReview_shouldDeleteAnswers() {
        User student = User.builder().userId(100L).build();
        ExamAttempt attempt = ExamAttempt.builder().attemptId(1L).user(student).mode("REVIEW").status("COMPLETED").build();
        when(attemptRepository.lockById(1L)).thenReturn(Optional.of(attempt));
        when(answerRepository.findByAttempt_AttemptId(1L)).thenReturn(List.of());
        when(startKeyRepository.findByAttempt_AttemptId(1L)).thenReturn(List.of());

        service.acknowledgeReview(100L, 1L);
        verify(answerRepository).deleteAll(anyList());
        verify(startKeyRepository).deleteAll(anyList());
    }

    @Test
    @DisplayName("[Normal] history - maps attempt rows when student has past attempts")
    void history_whenAttemptsExist_shouldReturnMappedItems() {
        Course course = Course.builder().courseId(2L).build();
        Exam exam = Exam.builder().examId(5L).course(course).mode(Exam.MODE_EXAM).maxScore(BigDecimal.TEN).build();
        User student = User.builder().userId(100L).build();
        ExamAttempt att = ExamAttempt.builder().attemptId(11L).exam(exam).user(student)
                .status("GRADED").totalScore(BigDecimal.valueOf(8))
                .startTime(java.time.Instant.now().minusSeconds(600))
                .submitTime(java.time.Instant.now()).build();

        when(examRepository.findById(5L)).thenReturn(Optional.of(exam));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(2L, 100L, "ACTIVE")).thenReturn(true);
        when(attemptRepository.findByUserUserIdAndExamExamIdOrderByStartTimeDescAttemptIdDesc(
                eq(100L), eq(5L), any(Pageable.class))).thenReturn(new PageImpl<>(List.of(att)));

        PageResponse<AttemptResponses.HistoryItem> page = service.history(100L, 5L, 0, 10);
        assertEquals(1, page.getTotalElements());
        assertEquals(11L, page.getContent().get(0).attemptId());
    }

    @Test
    @DisplayName("[Normal] checkAnswer - returns cached result when locked and grades ORDERING in practice mode")
    void checkAnswer_whenCachedOrOrdering_shouldReturnCheckResult() throws Exception {
        User student = User.builder().userId(100L).build();
        ExamAttempt attempt = ExamAttempt.builder().attemptId(1L).user(student)
                .status("IN_PROGRESS").mode(Exam.MODE_PRACTICE).build();
        AttemptResponses.CheckResult cached = new AttemptResponses.CheckResult(true, true, List.of(), null, "cached");
        AttemptAnswer lockedRow = AttemptAnswer.builder().attemptAnswerId(10L).isLocked(true)
                .checkResult(objectMapper.writeValueAsString(cached)).build();

        when(attemptRepository.lockById(1L)).thenReturn(Optional.of(attempt));
        when(autoSubmitter.isExpired(eq(attempt), any())).thenReturn(false);
        when(answerRepository.findByAttemptIdAndQuestionId(1L, 20L)).thenReturn(Optional.of(lockedRow));

        AttemptResponses.CheckResult res1 = service.checkAnswer(100L, 1L, 20L, null);
        assertTrue(res1.isCorrect());
        assertEquals("cached", res1.explanation());

        // Non-locked ORDERING question
        Question q = Question.builder().questionId(21L).questionType("ORDERING").aiExplanation("Order 1->2")
                .aiExplanationVersion(1).build();
        AttemptAnswer row2 = AttemptAnswer.builder().attemptAnswerId(11L).question(q).questionVersion(1)
                .weightSnapshot(BigDecimal.ONE).displaySnapshot("{}").keySnapshot("{}").build();
        Snapshots.DisplayQuestion disp = new Snapshots.DisplayQuestion(21L, 1, "ORDERING", "Order?",
                List.of(new Snapshots.DisplayOption(1L, "A"), new Snapshots.DisplayOption(2L, "B")),
                null, null, null);
        Snapshots.KeySnapshot key = new Snapshots.KeySnapshot(List.of(), List.of(1L, 2L), List.of(), List.of(), null, null);
        when(answerRepository.findByAttemptIdAndQuestionId(1L, 21L)).thenReturn(Optional.of(row2));
        when(paperFactory.read("{}", Snapshots.DisplayQuestion.class)).thenReturn(disp);
        when(paperFactory.questionType(row2, disp)).thenReturn("ORDERING");
        when(paperFactory.read("{}", Snapshots.KeySnapshot.class)).thenReturn(key);
        when(paperFactory.writeResponse(any())).thenReturn("{\"orderedOptionIds\":[1,2]}");

        var bodyNode = objectMapper.readTree("{\"orderedOptionIds\":[1,2]}");
        AttemptResponses.CheckResult res2 = service.checkAnswer(100L, 1L, 21L, new AttemptRequests.Check(bodyNode));
        assertTrue(res2.supported());
        assertTrue(res2.isCorrect());
        assertEquals(List.of(1L, 2L), res2.correctAnswer().orderedOptionIds());
        assertEquals("Order 1->2", res2.explanation());
    }

    @Test
    @DisplayName("[Normal] result - maps MATCHING, FILL_BLANK keys and ESSAY rubric criteria and feedback")
    void result_whenSubmittedWithComplexTypesAndRubric_shouldMapKeysAndCriteria() throws Exception {
        User student = User.builder().userId(100L).build();
        Course course = Course.builder().courseId(2L).build();
        Exam exam = Exam.builder().examId(5L).course(course).title("Final").maxScore(BigDecimal.TEN).mode(Exam.MODE_EXAM).build();
        ExamAttempt attempt = ExamAttempt.builder().attemptId(1L).exam(exam).user(student)
                .status("GRADED").totalScore(BigDecimal.valueOf(8))
                .startTime(Instant.now().minusSeconds(300)).submitTime(Instant.now()).build();

        Question qMatch = Question.builder().questionId(31L).questionType("MATCHING").build();
        Question qFill = Question.builder().questionId(32L).questionType("FILL_BLANK").build();
        Question qEssay = Question.builder().questionId(33L).questionType("ESSAY").build();

        AttemptAnswer aMatch = AttemptAnswer.builder().attemptAnswerId(1L).question(qMatch)
                .weightSnapshot(BigDecimal.ONE).scoreEarned(BigDecimal.valueOf(3)).isCorrect(true)
                .displaySnapshot("d1").keySnapshot("k1").build();
        AttemptAnswer aFill = AttemptAnswer.builder().attemptAnswerId(2L).question(qFill)
                .weightSnapshot(BigDecimal.ONE).scoreEarned(BigDecimal.valueOf(3)).isCorrect(true)
                .displaySnapshot("d2").keySnapshot("k2").build();
        AttemptAnswer aEssay = AttemptAnswer.builder().attemptAnswerId(3L).question(qEssay)
                .weightSnapshot(BigDecimal.ONE).scoreEarned(BigDecimal.valueOf(2)).gradingStatus("AI_GRADED")
                .displaySnapshot("d3").keySnapshot("k3")
                .aiCriteriaScores("{\"criteria\":[{\"criterionId\":\"c1\",\"points\":2.0,\"feedback\":\"Good depth\"}]}")
                .aiFeedbackJson("{\"overallFeedback\":\"Well written\"}").build();

        Snapshots.DisplayQuestion dMatch = new Snapshots.DisplayQuestion(31L, 1, "MATCHING", "Match", null, null, null, null);
        Snapshots.DisplayQuestion dFill = new Snapshots.DisplayQuestion(32L, 2, "FILL_BLANK", "Fill", null, null, null, null);
        Snapshots.DisplayQuestion dEssay = new Snapshots.DisplayQuestion(33L, 3, "ESSAY", "Essay", null, null, null, null);
        Snapshots.KeySnapshot kMatch = new Snapshots.KeySnapshot(List.of(), List.of(), List.of(),
                List.of(new Snapshots.Pair("L1", "R1")), null, null);
        Snapshots.KeySnapshot kFill = new Snapshots.KeySnapshot(List.of(), List.of(),
                List.of(new Snapshots.Blank(1, List.of("ans1"), false)), List.of(), null, null);
        Snapshots.KeySnapshot kEssay = new Snapshots.KeySnapshot(List.of(), List.of(), List.of(), List.of(),
                new Snapshots.Rubric(List.of(new Snapshots.Criterion("c1", "Clarity", BigDecimal.ONE))), null);

        when(attemptRepository.findById(1L)).thenReturn(Optional.of(attempt));
        lenient().when(paperFactory.read(isNull(), eq(Snapshots.ExamSnapshot.class))).thenReturn(null);
        when(answerRepository.findByAttemptIdOrdered(1L)).thenReturn(List.of(aMatch, aFill, aEssay));
        when(questionRepository.findAllByQuestionIdIn(anySet())).thenReturn(List.of(qMatch, qFill, qEssay));
        when(paperFactory.read("d1", Snapshots.DisplayQuestion.class)).thenReturn(dMatch);
        when(paperFactory.read("d2", Snapshots.DisplayQuestion.class)).thenReturn(dFill);
        when(paperFactory.read("d3", Snapshots.DisplayQuestion.class)).thenReturn(dEssay);
        lenient().when(paperFactory.read("k1", Snapshots.KeySnapshot.class)).thenReturn(kMatch);
        lenient().when(paperFactory.read("k2", Snapshots.KeySnapshot.class)).thenReturn(kFill);
        lenient().when(paperFactory.read("k3", Snapshots.KeySnapshot.class)).thenReturn(kEssay);
        when(paperFactory.readResponse(aEssay.getAiCriteriaScores())).thenReturn(objectMapper.readTree(aEssay.getAiCriteriaScores()));
        when(paperFactory.readResponse(aEssay.getAiFeedbackJson())).thenReturn(objectMapper.readTree(aEssay.getAiFeedbackJson()));
        lenient().when(paperFactory.readResponse(isNull())).thenReturn(null);

        AttemptResponses.Result rev = service.result(100L, 1L);
        assertEquals(3, rev.questions().size());
        assertEquals(1, rev.questions().get(0).correctAnswer().pairs().size());
        assertEquals(List.of("ans1"), rev.questions().get(1).correctAnswer().blanks().get("1"));
        assertEquals(1, rev.questions().get(2).criteria().size());
        assertEquals("Well written", rev.questions().get(2).overallFeedback());
    }

    @Test
    @DisplayName("[Normal] get - includes practiceKey for PRACTICE_EXAM attempt")
    void get_whenPracticeExam_shouldIncludePracticeKey() {
        User student = User.builder().userId(100L).build();
        Exam exam = Exam.builder().examId(5L).title("Practice").maxScore(BigDecimal.TEN).mode(Exam.MODE_PRACTICE_EXAM).build();
        ExamAttempt attempt = ExamAttempt.builder().attemptId(1L).exam(exam).user(student)
                .status("IN_PROGRESS").mode(Exam.MODE_PRACTICE_EXAM).startTime(Instant.now()).build();
        Question q = Question.builder().questionId(20L).questionType("SINGLE_CHOICE")
                .aiExplanation("Because X").aiExplanationVersion(1).build();
        AttemptAnswer row = AttemptAnswer.builder().attemptAnswerId(1L).question(q)
                .questionVersion(1).weightSnapshot(BigDecimal.ONE).displaySnapshot("d1").keySnapshot("k1").build();
        Snapshots.DisplayQuestion disp = new Snapshots.DisplayQuestion(20L, 1, "SINGLE_CHOICE", "Q?", List.of(), null, null, null);
        Snapshots.KeySnapshot key = new Snapshots.KeySnapshot(List.of(1L), List.of(), List.of(), List.of(), null, null);

        when(attemptRepository.findById(1L)).thenReturn(Optional.of(attempt));
        lenient().when(paperFactory.read(isNull(), eq(Snapshots.ExamSnapshot.class))).thenReturn(null);
        when(answerRepository.findByAttemptIdOrdered(1L)).thenReturn(List.of(row));
        when(questionRepository.findAllByQuestionIdIn(anySet())).thenReturn(List.of(q));
        when(paperFactory.read("d1", Snapshots.DisplayQuestion.class)).thenReturn(disp);
        lenient().when(paperFactory.questionType(row, disp)).thenReturn("SINGLE_CHOICE");
        lenient().when(paperFactory.read("k1", Snapshots.KeySnapshot.class)).thenReturn(key);

        AttemptResponses.Session sess = service.get(100L, 1L);
        assertEquals(1, sess.questions().size());
        assertNotNull(sess.questions().get(0).key());
        assertEquals(List.of(1L), sess.questions().get(0).key().correctOptionIds());
    }

    @Test
    @DisplayName("[Normal] start - returns existing session on matching idempotencyKey and throws on active attempt conflict")
    void start_whenIdempotencyKeyOrActiveAttemptExists_shouldReturnOrThrowConflict() {
        User student = User.builder().userId(100L).build();
        Course course = Course.builder().courseId(2L).build();
        Exam exam = Exam.builder().examId(5L).course(course).title("Midterm").durationMinutes(45)
                .maxScore(BigDecimal.TEN).mode(Exam.MODE_EXAM).status("PUBLISHED").build();
        ExamAttempt existing = ExamAttempt.builder().attemptId(99L).exam(exam).user(student)
                .status("IN_PROGRESS").mode(Exam.MODE_EXAM).startTime(Instant.now()).build();

        when(transactionManager.getTransaction(any())).thenReturn(mock(org.springframework.transaction.TransactionStatus.class));
        when(examRepository.findById(5L)).thenReturn(Optional.of(exam));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(2L, 100L, "ACTIVE")).thenReturn(true);
        when(userRepository.findForUpdate(100L)).thenReturn(Optional.of(student));
        when(startKeyRepository.findByUserUserIdAndIdempotencyKey(100L, "idem-1"))
                .thenReturn(Optional.of(com.examprep.entities.AttemptStartKey.builder()
                        .attempt(existing).expiresAt(Instant.now().plusSeconds(60)).build()));
        when(attemptRepository.findById(99L)).thenReturn(Optional.of(existing));
        when(answerRepository.findByAttemptIdOrdered(99L)).thenReturn(List.of());
        lenient().when(paperFactory.read(isNull(), eq(Snapshots.ExamSnapshot.class))).thenReturn(null);

        AttemptResponses.Session resumed = service.start(100L, 5L, "idem-1");
        assertEquals(99L, resumed.attemptId());

        // Active attempt conflict when no idempotencyKey
        when(attemptRepository.findActiveAttemptId(5L, 100L)).thenReturn(Optional.of(99L));
        when(attemptRepository.lockById(99L)).thenReturn(Optional.of(existing));
        when(autoSubmitter.isExpired(eq(existing), any())).thenReturn(false);
        assertThrows(BaseException.class, () -> service.start(100L, 5L, null));
    }

    @Test
    @DisplayName("[Normal] saveDrafts - returns saved drafts or closes expired attempt when empty")
    void saveDrafts_whenWriterReturnsSavedOrEmpty_shouldReturnOrThrowExpired() throws Exception {
        AttemptRequests.DraftSave body = new AttemptRequests.DraftSave(List.of(
                new AttemptRequests.DraftSave.Draft(20L, 1, objectMapper.readTree("{\"selectedOptionIds\":[1]}"))
        ));
        AttemptResponses.DraftSaved expected = new AttemptResponses.DraftSaved(
                List.of(new AttemptResponses.Saved(20L, 1)), List.of(), Instant.now().plusSeconds(600));
        when(writer.saveDrafts(100L, 1L, body)).thenReturn(Optional.of(expected));

        AttemptResponses.DraftSaved res = service.saveDrafts(100L, 1L, body);
        assertEquals(1, res.saved().size());

        when(writer.saveDrafts(100L, 1L, body)).thenReturn(Optional.empty());
        assertThrows(BaseException.class, () -> service.saveDrafts(100L, 1L, body));
        verify(autoSubmitter).closeExpired(eq(1L), eq(100L), any());
    }
}
