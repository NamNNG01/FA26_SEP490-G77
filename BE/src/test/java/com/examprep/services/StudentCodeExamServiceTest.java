package com.examprep.services;

import com.examprep.dto.PageResponse;
import com.examprep.dto.student.CodeExamRequests;
import com.examprep.dto.student.CodeExamResponses;
import com.examprep.entities.CodeQuestionConfig;
import com.examprep.entities.CodeSubmission;
import com.examprep.entities.CodeTestCase;
import com.examprep.entities.Course;
import com.examprep.entities.Exam;
import com.examprep.entities.ExamAttempt;
import com.examprep.entities.ExamQuestion;
import com.examprep.entities.Question;
import com.examprep.exceptions.BadRequestException;
import com.examprep.exceptions.ForbiddenException;
import com.examprep.exceptions.ResourceNotFoundException;
import com.examprep.repositories.AttemptAnswerRepository;
import com.examprep.repositories.CodeQuestionConfigRepository;
import com.examprep.repositories.CodeSubmissionRepository;
import com.examprep.repositories.CodeTestCaseRepository;
import com.examprep.repositories.EnrollmentRepository;
import com.examprep.repositories.ExamAttemptRepository;
import com.examprep.repositories.ExamQuestionRepository;
import com.examprep.repositories.ExamRepository;
import com.examprep.repositories.QuestionPracticeSessionQuestionRepository;
import com.examprep.repositories.QuestionRepository;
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

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class StudentCodeExamServiceTest {

    @Mock private ExamRepository examRepository;
    @Mock private EnrollmentRepository enrollmentRepository;
    @Mock private ExamQuestionRepository examLinkRepository;
    @Mock private QuestionRepository questionRepository;
    @Mock private CodeQuestionConfigRepository configRepository;
    @Mock private CodeTestCaseRepository fixtureRepository;
    @Mock private ExamAttemptRepository attemptRepository;
    @Mock private AttemptAnswerRepository answerRepository;
    @Mock private QuestionPracticeSessionQuestionRepository practiceSessionQuestionRepository;
    @Mock private CodeSubmissionRepository submissionRepository;
    @Mock private PistonClient pistonClient;
    @Mock private AttemptPaperFactory paperFactory;
    @Mock private AttemptAutoSubmitter autoSubmitter;
    @Mock private PlatformTransactionManager transactionManager;
    @Mock private CodeAnswerJudge judge;
    @Mock private EntityManager entityManager;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private StudentCodeExamServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new StudentCodeExamServiceImpl(
                examRepository, enrollmentRepository, examLinkRepository,
                questionRepository, configRepository, fixtureRepository,
                attemptRepository, answerRepository, practiceSessionQuestionRepository,
                submissionRepository, pistonClient, paperFactory, objectMapper,
                autoSubmitter, transactionManager, judge, entityManager
        );
    }

    @Test
    @DisplayName("[Normal] questions - returns code questions and sample test case for enrolled student")
    void questions_whenEnrolled_shouldReturnCodeQuestionsWithoutHiddenFixtures() {
        // Arrange
        Course course = Course.builder().courseId(5L).build();
        Exam exam = Exam.builder().examId(1L).course(course).title("Midterm Code").durationMinutes(60).status("PUBLISHED").build();
        Question q = Question.builder().questionId(10L).questionType("CODE").content("Print sum").build();
        ExamQuestion link = ExamQuestion.builder().exam(exam).question(q).orderIndex(1).build();
        CodeQuestionConfig cfg = CodeQuestionConfig.builder().questionId(10L).codeTemplate("def solve(): pass").build();
        CodeTestCase pub = CodeTestCase.builder().testCaseId(1L).hidden(false).inputData("1 2").expectedOutput("3").build();
        CodeTestCase hid = CodeTestCase.builder().testCaseId(2L).hidden(true).inputData("9 9").expectedOutput("18").build();

        when(examRepository.findById(1L)).thenReturn(Optional.of(exam));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(true);
        when(examLinkRepository.findByExamExamIdOrderByOrderIndexAscExamQuestionIdAsc(1L)).thenReturn(List.of(link));
        when(attemptRepository.findActiveAttempt(1L, 100L, "IN_PROGRESS")).thenReturn(Optional.empty());
        when(questionRepository.findDeliverableWithAccessRelationsByQuestionIdIn(List.of(10L))).thenReturn(List.of(q));
        when(judge.configs(List.of(10L))).thenReturn(Map.of(10L, cfg));
        when(judge.fixtures(List.of(10L))).thenReturn(Map.of(10L, List.of(pub, hid)));
        when(judge.language(cfg)).thenReturn("PYTHON");

        // Act
        CodeExamResponses.Questions res = service.questions(100L, 1L);

        // Assert
        assertEquals(1, res.questions().size());
        assertEquals("1 2", res.questions().get(0).sampleInput());
        assertEquals("3", res.questions().get(0).sampleOutput());
    }

    @Test
    @DisplayName("[Abnormal] questions - throws ForbiddenException when student is not enrolled")
    void questions_whenNotEnrolled_shouldThrowForbidden() {
        // Arrange
        Course course = Course.builder().courseId(5L).build();
        Exam exam = Exam.builder().examId(1L).course(course).status("PUBLISHED").build();
        when(examRepository.findById(1L)).thenReturn(Optional.of(exam));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(false);

        // Act & Assert
        assertThrows(ForbiddenException.class, () -> service.questions(100L, 1L));
    }

    @Test
    @DisplayName("[Normal] run - executes code against PistonClient using explicit or sample stdin")
    void run_whenInActiveExam_shouldExecutePistonAndReturnRunResult() {
        // Arrange
        Course course = Course.builder().courseId(5L).build();
        Question q = Question.builder().questionId(10L).questionType("CODE").course(course).build();
        ExamAttempt activeAttempt = ExamAttempt.builder().attemptId(99L).build();
        CodeQuestionConfig cfg = CodeQuestionConfig.builder().questionId(10L).build();

        when(answerRepository.findRunnableAttempts(10L, 100L)).thenReturn(List.of(activeAttempt));
        when(autoSubmitter.isExpired(eq(activeAttempt), any())).thenReturn(false);
        when(practiceSessionQuestionRepository.existsInActiveSession(10L, 100L)).thenReturn(false);
        when(questionRepository.findDeliverableById(10L)).thenReturn(Optional.of(q));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(true);
        when(configRepository.findById(10L)).thenReturn(Optional.of(cfg));
        when(judge.timeLimit(cfg)).thenReturn(5000);
        when(judge.memoryLimit(cfg)).thenReturn(256);
        when(pistonClient.run(eq("PYTHON"), anyString(), eq("42"), eq(5000), eq(256)))
                .thenReturn(new PistonClient.RunOutcome("OK", "42\n", "", 15));

        CodeExamRequests.Run req = new CodeExamRequests.Run(10L, "PYTHON", "print(input())", "42");

        // Act
        CodeExamResponses.RunResult res = service.run(100L, req);

        // Assert
        assertEquals("OK", res.status());
        assertEquals("42\n", res.stdout());
        assertEquals(15, res.executionTimeMs());
    }

    @Test
    @DisplayName("[Abnormal] run - throws ResourceNotFoundException when question is not in active attempt or practice")
    void run_whenNoActiveAttemptOrPractice_shouldThrowNotFound() {
        // Arrange
        when(answerRepository.findRunnableAttempts(10L, 100L)).thenReturn(List.of());
        when(practiceSessionQuestionRepository.existsInActiveSession(10L, 100L)).thenReturn(false);

        CodeExamRequests.Run req = new CodeExamRequests.Run(10L, "PYTHON", "print(1)", "");

        // Act & Assert
        assertThrows(ResourceNotFoundException.class, () -> service.run(100L, req));
    }

    @Test
    @DisplayName("[Normal] languages & submissions - lists supported languages and submission history")
    void languagesAndSubmissions_whenValid_shouldReturnListAndPage() {
        // Arrange
        Course course = Course.builder().courseId(5L).build();
        Exam exam = Exam.builder().examId(1L).course(course).status("PUBLISHED").build();
        ExamAttempt attempt = ExamAttempt.builder().attemptId(9L).exam(exam).build();
        Question q = Question.builder().questionId(10L).build();
        CodeSubmission sub = CodeSubmission.builder()
                .submissionId(7L).attempt(attempt).question(q).language("PYTHON")
                .status("PASSED").passedCount(2).totalCount(2).submittedAt(Instant.now()).build();

        when(examRepository.findById(1L)).thenReturn(Optional.of(exam));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(true);
        when(submissionRepository.findHistory(eq(100L), eq(1L), isNull(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(sub)));

        // Act
        List<CodeExamResponses.Language> langs = service.languages();
        PageResponse<CodeExamResponses.SubmissionItem> page = service.submissions(100L, 1L, null, 0, 10);

        // Assert
        assertFalse(langs.isEmpty());
        assertEquals(1, page.getContent().size());
        assertEquals("PASSED", page.getContent().get(0).status());
        assertThrows(BadRequestException.class, () -> service.submissions(100L, 1L, null, -1, 10));
    }

    @Test
    @DisplayName("[Normal] submit - evaluates test cases via CodeAnswerJudge and returns PASSED result")
    void submit_whenAllTestCasesPass_shouldReturnPassedResult() {
        when(transactionManager.getTransaction(any())).thenReturn(mock(org.springframework.transaction.TransactionStatus.class));
        Course course = Course.builder().courseId(5L).build();
        Exam exam = Exam.builder().examId(1L).course(course).status("PUBLISHED")
                .maxScore(java.math.BigDecimal.TEN).build();
        Question q = Question.builder().questionId(10L).questionType("CODE")
                .status("ACTIVE").approvalStatus("APPROVED").course(course).build();
        ExamAttempt attempt = ExamAttempt.builder().attemptId(99L).exam(exam).status("IN_PROGRESS")
                .user(com.examprep.entities.User.builder().userId(100L).build()).build();
        com.examprep.entities.AttemptAnswer ans = com.examprep.entities.AttemptAnswer.builder()
                .attemptAnswerId(1L).attempt(attempt).question(q).weightSnapshot(java.math.BigDecimal.ONE).build();
        CodeQuestionConfig cfg = CodeQuestionConfig.builder().questionId(10L).build();
        CodeTestCase tc = CodeTestCase.builder().testCaseId(1L).question(q).inputData("1 2").expectedOutput("3").hidden(false).build();

        when(examRepository.findById(1L)).thenReturn(Optional.of(exam));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(true);
        when(attemptRepository.findActiveAttemptId(1L, 100L)).thenReturn(Optional.of(99L));
        when(attemptRepository.lockById(99L)).thenReturn(Optional.of(attempt));
        when(autoSubmitter.isExpired(eq(attempt), any())).thenReturn(false);
        when(autoSubmitter.codeJudgingInProgress(eq(attempt), any())).thenReturn(false);
        when(judge.configs(java.util.Set.of(10L))).thenReturn(Map.of(10L, cfg));
        when(judge.fixtures(java.util.Set.of(10L))).thenReturn(Map.of(10L, List.of(tc)));
        when(answerRepository.findByAttemptIdOrdered(99L)).thenReturn(List.of(ans));
        when(examLinkRepository.findByExamExamIdOrderByOrderIndexAscExamQuestionIdAsc(1L)).thenReturn(List.of());
        when(questionRepository.findActiveWithAccessRelationsByQuestionIdIn(java.util.Set.of(10L))).thenReturn(List.of(q));

        CodeAnswerJudge.Plan plan = new CodeAnswerJudge.Plan(
                10L, "PYTHON", "print(3)", null, List.of(), java.math.BigDecimal.TEN, 5000, 262144);
        CodeAnswerJudge.Verdict verdict = new CodeAnswerJudge.Verdict(List.of(), null);
        when(judge.plan(eq(10L), eq("PYTHON"), eq("print(3)"), any(), eq(cfg), eq(List.of(tc)))).thenReturn(plan);
        when(judge.judge(eq(List.of(plan)), eq(false))).thenReturn(Map.of(10L, verdict));
        when(judge.persist(eq(ans), eq(plan), eq(verdict), any()))
                .thenReturn(new CodeExamResponses.CaseResult(10L, "PASSED", 1, 1, null));

        CodeExamResponses.Submitted res = service.submit(
                100L, new CodeExamRequests.Submit(1L, List.of(new CodeExamRequests.Answer(10L, "PYTHON", "print(3)"))));
        assertEquals(1, res.results().size());
        assertEquals("PASSED", res.results().get(0).status());
        assertEquals(1, res.results().get(0).testCasesPassed());
    }

    @Test
    @DisplayName("[Abnormal] submit - releases judging token and rethrows when judge throws")
    void submit_whenJudgeThrows_shouldReleaseJudgingTokenAndRethrow() {
        when(transactionManager.getTransaction(any())).thenReturn(mock(org.springframework.transaction.TransactionStatus.class));
        Course course = Course.builder().courseId(5L).build();
        Exam exam = Exam.builder().examId(1L).course(course).status("PUBLISHED").maxScore(java.math.BigDecimal.TEN).build();
        Question q = Question.builder().questionId(10L).questionType("CODE")
                .status("ACTIVE").approvalStatus("APPROVED").course(course).build();
        ExamAttempt attempt = ExamAttempt.builder().attemptId(99L).exam(exam).status("IN_PROGRESS")
                .user(com.examprep.entities.User.builder().userId(100L).build()).build();
        com.examprep.entities.AttemptAnswer ans = com.examprep.entities.AttemptAnswer.builder()
                .attemptAnswerId(1L).attempt(attempt).question(q).weightSnapshot(java.math.BigDecimal.ONE).build();
        CodeQuestionConfig cfg = CodeQuestionConfig.builder().questionId(10L).build();
        CodeTestCase tc = CodeTestCase.builder().testCaseId(1L).question(q).inputData("1 2").expectedOutput("3").hidden(false).build();

        when(examRepository.findById(1L)).thenReturn(Optional.of(exam));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(true);
        when(attemptRepository.findActiveAttemptId(1L, 100L)).thenReturn(Optional.of(99L));
        when(attemptRepository.lockById(99L)).thenReturn(Optional.of(attempt));
        when(autoSubmitter.isExpired(eq(attempt), any())).thenReturn(false);
        when(autoSubmitter.codeJudgingInProgress(eq(attempt), any())).thenReturn(false);
        when(judge.configs(java.util.Set.of(10L))).thenReturn(Map.of(10L, cfg));
        when(judge.fixtures(java.util.Set.of(10L))).thenReturn(Map.of(10L, List.of(tc)));
        when(answerRepository.findByAttemptIdOrdered(99L)).thenReturn(List.of(ans));
        when(examLinkRepository.findByExamExamIdOrderByOrderIndexAscExamQuestionIdAsc(1L)).thenReturn(List.of());
        when(questionRepository.findActiveWithAccessRelationsByQuestionIdIn(java.util.Set.of(10L))).thenReturn(List.of(q));
        CodeAnswerJudge.Plan plan = new CodeAnswerJudge.Plan(
                10L, "PYTHON", "print(3)", null, List.of(), java.math.BigDecimal.TEN, 5000, 262144);
        when(judge.plan(eq(10L), eq("PYTHON"), eq("print(3)"), any(), eq(cfg), eq(List.of(tc)))).thenReturn(plan);
        when(judge.judge(eq(List.of(plan)), eq(false))).thenThrow(new RuntimeException("Piston down"));

        assertThrows(RuntimeException.class, () -> service.submit(
                100L, new CodeExamRequests.Submit(1L, List.of(new CodeExamRequests.Answer(10L, "PYTHON", "print(3)")))));
        assertNull(attempt.getCodeJudgingToken());
    }

    @Test
    @DisplayName("[Normal] submissions - replays testResults JSON and masks hidden or failed expectedOutput")
    void submissions_withTestResultsJson_shouldMaskHiddenAndFailedExpectedOutput() {
        Course course = Course.builder().courseId(5L).build();
        Exam exam = Exam.builder().examId(1L).course(course).status("PUBLISHED").build();
        ExamAttempt attempt = ExamAttempt.builder().attemptId(9L).exam(exam).build();
        Question q = Question.builder().questionId(10L).build();
        CodeTestCase pub = CodeTestCase.builder().testCaseId(1L).question(q).orderIndex(1).hidden(false).inputData("1").expectedOutput("2").build();
        CodeTestCase hid = CodeTestCase.builder().testCaseId(2L).question(q).orderIndex(2).hidden(true).inputData("9").expectedOutput("10").build();
        String resultsJson = "[{\"testCaseId\":1,\"passed\":true,\"stdout\":\"2\"},{\"testCaseId\":2,\"passed\":false,\"stdout\":\"9\"}]";
        CodeSubmission sub = CodeSubmission.builder()
                .submissionId(7L).attempt(attempt).question(q).language("PYTHON")
                .status("PARTIAL").passedCount(1).totalCount(2).testResults(resultsJson).submittedAt(Instant.now()).build();

        when(examRepository.findById(1L)).thenReturn(Optional.of(exam));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(true);
        when(submissionRepository.findHistory(eq(100L), eq(1L), isNull(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(sub)));
        when(judge.fixtures(anyCollection())).thenReturn(Map.of(10L, List.of(pub, hid)));

        PageResponse<CodeExamResponses.SubmissionItem> page = service.submissions(100L, 1L, null, 0, 10);
        assertEquals(1, page.getContent().size());
        List<CodeExamResponses.TestCaseOutcome> outcomes = page.getContent().get(0).testCases();
        assertEquals(2, outcomes.size());
        assertEquals("2", outcomes.get(0).expectedOutput());
        assertNull(outcomes.get(1).inputData());
        assertNull(outcomes.get(1).expectedOutput());
    }
}
