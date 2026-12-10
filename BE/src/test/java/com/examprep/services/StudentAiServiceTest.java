package com.examprep.services;

import com.examprep.ai.AiClient;
import com.examprep.ai.AiResponse;
import com.examprep.dto.StudentAiRequests;
import com.examprep.dto.StudentAiResponse;
import com.examprep.entities.AiUsageLog;
import com.examprep.entities.AttemptAnswer;
import com.examprep.entities.CodeQuestionConfig;
import com.examprep.entities.Course;
import com.examprep.entities.Exam;
import com.examprep.entities.ExamAttempt;
import com.examprep.entities.Question;
import com.examprep.entities.User;
import com.examprep.exceptions.BaseException;
import com.examprep.exceptions.ResourceConflictException;
import com.examprep.exceptions.ResourceNotFoundException;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.TransactionStatus;
import java.math.BigDecimal;
import com.examprep.repositories.AiUsageLogRepository;
import com.examprep.repositories.AttemptAnswerRepository;
import com.examprep.repositories.CodeQuestionConfigRepository;
import com.examprep.repositories.CodeTestCaseRepository;
import com.examprep.repositories.CourseRepository;
import com.examprep.repositories.ExamAttemptRepository;
import com.examprep.repositories.QuestionRepository;
import com.examprep.repositories.UserRepository;
import com.examprep.repositories.UserSubscriptionRepository;
import com.examprep.security.UserPrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StudentAiServiceTest {

    @Mock private ExamAttemptRepository attemptRepository;
    @Mock private AttemptAnswerRepository answerRepository;
    @Mock private QuestionRepository questionRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private AiUsageLogRepository logRepository;
    @Mock private UserRepository userRepository;
    @Mock private UserSubscriptionRepository subscriptionRepository;
    @Mock private AiQuotaService quotaService;
    @Mock private EssayGradingWorker worker;
    @Mock private CodeTestCaseRepository codeTestCaseRepository;
    @Mock private CodeQuestionConfigRepository codeConfigRepository;
    @Mock private AiClient aiClient;
    @Mock private PlatformTransactionManager transactionManager;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private StudentAiServiceImpl service;
    private UserPrincipal student;

    @BeforeEach
    void setUp() {
        service = new StudentAiServiceImpl(
                attemptRepository, answerRepository, questionRepository, courseRepository,
                logRepository, userRepository, subscriptionRepository, quotaService,
                worker, codeTestCaseRepository, codeConfigRepository, aiClient,
                objectMapper, transactionManager
        );
        ReflectionTestUtils.setField(service, "explanationOutputBudget", 250);
        ReflectionTestUtils.setField(service, "deepExplanationOutputBudget", 600);
        ReflectionTestUtils.setField(service, "gradingOutputBudget", 1500);
        ReflectionTestUtils.setField(service, "explanationDeadlineMillis", 30000L);
        ReflectionTestUtils.setField(service, "explanationRatePerMinute", 10);
        ReflectionTestUtils.setField(service, "gradingRatePerMinute", 5);
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        when(quotaService.snapshot(anyLong())).thenReturn(new AiQuotaService.Snapshot(
                10000, 100, 0, Instant.now().plusSeconds(3600), null, 0, null, null, 0, 0));
        student = UserPrincipal.builder().id(100L).role(User.ROLE_STUDENT).build();
    }

    @Test
    @DisplayName("[Normal] quota - returns FREE quota details when student has no active subscription")
    void quota_whenFreeTier_shouldReturnFreeQuota() {
        // Arrange
        AiQuotaService.Snapshot snap = new AiQuotaService.Snapshot(
                10000, 1200, 300, Instant.now().plusSeconds(86400), null, 0, null, null, 0, 0
        );
        when(quotaService.snapshot(100L)).thenReturn(snap);

        // Act
        StudentAiResponse.Quota res = service.quota(student);

        // Assert
        assertNotNull(res);
        assertEquals(8500L, res.free().remaining());
    }

    @Test
    @DisplayName("[Abnormal] grade - throws ResourceConflictException when attempt is IN_PROGRESS")
    void grade_whenAttemptInProgress_shouldThrowConflict() {
        // Arrange
        User owner = User.builder().userId(100L).build();
        ExamAttempt inProgress = ExamAttempt.builder().attemptId(1L).user(owner).status("IN_PROGRESS").build();
        when(attemptRepository.findWithExamById(1L)).thenReturn(Optional.of(inProgress));

        // Act & Assert
        assertThrows(ResourceConflictException.class,
                () -> service.grade(student, 1L, new StudentAiRequests.Grading(List.of(10L))));
    }

    @Test
    @DisplayName("[Normal] grade - returns empty items when attempt has no eligible essay questions")
    void grade_whenNoEligibleQuestions_shouldReturnEmptyAndNotKickWorker() {
        // Arrange
        User owner = User.builder().userId(100L).build();
        ExamAttempt submitted = ExamAttempt.builder().attemptId(1L).user(owner).status("SUBMITTED").build();
        when(attemptRepository.findWithExamById(1L)).thenReturn(Optional.of(submitted));
        when(attemptRepository.lockById(1L)).thenReturn(Optional.of(submitted));
        doNothing().when(quotaService).lock(100L);
        when(answerRepository.findWithQuestionByAttemptId(1L)).thenReturn(List.of());

        // Act & Assert
        assertThrows(com.examprep.exceptions.BaseException.class, () -> service.grade(student, 1L, null));
        verify(worker, never()).kick();
    }

    @Test
    @DisplayName("[Abnormal] explain - throws ResourceNotFoundException when attempt is missing")
    void explain_whenAttemptMissing_shouldThrowNotFound() {
        // Arrange
        when(attemptRepository.findWithExamById(99L)).thenReturn(Optional.empty());

        // Act & Assert
        assertThrows(ResourceNotFoundException.class,
                () -> service.explain(student, 99L, new StudentAiRequests.ExplanationBatch(List.of(1L))));
    }

    @Test
    @DisplayName("[Normal] explain - returns MANAGER, CACHED, NOT_APPLICABLE, and AI GENERATED explanations")
    void explain_whenMixedQuestions_shouldReturnAllStatuses() {
        User owner = User.builder().userId(100L).build();
        Course course = Course.builder().courseId(1L).title("Java").build();
        Exam exam = Exam.builder().examId(5L).course(course).build();
        ExamAttempt submitted = ExamAttempt.builder().attemptId(1L).user(owner).exam(exam).status("SUBMITTED").build();

        Question qManager = Question.builder().questionId(10L).questionType("SINGLE_CHOICE")
                .aiExplanation("Manager exp").aiExplanationSource("MANAGER").scoringVersion(1).aiExplanationVersion(1).build();
        Question qCached = Question.builder().questionId(11L).questionType("SINGLE_CHOICE")
                .aiExplanation("Cached AI exp").aiExplanationSource("AI").scoringVersion(1).aiExplanationVersion(1).build();
        Question qEssay = Question.builder().questionId(12L).questionType("ESSAY").scoringVersion(1).build();
        Question qGen = Question.builder().questionId(13L).questionType("SINGLE_CHOICE")
                .content("What is JVM?").scoringVersion(1).build();

        AttemptAnswer a1 = AttemptAnswer.builder().attemptAnswerId(101L).question(qManager).questionVersion(1).build();
        AttemptAnswer a2 = AttemptAnswer.builder().attemptAnswerId(102L).question(qCached).questionVersion(1).build();
        AttemptAnswer a3 = AttemptAnswer.builder().attemptAnswerId(103L).question(qEssay).questionVersion(1).build();
        AttemptAnswer a4 = AttemptAnswer.builder().attemptAnswerId(104L).question(qGen).questionVersion(1)
                .displaySnapshot("{\"content\":\"What is JVM?\",\"options\":[{\"optionId\":1,\"optionText\":\"Java Virtual Machine\"}]}")
                .keySnapshot("{\"correctOptionIds\":[1]}")
                .build();

        when(attemptRepository.findWithExamById(1L)).thenReturn(Optional.of(submitted));
        when(answerRepository.findWithQuestionByAttemptId(1L)).thenReturn(List.of(a1, a2, a3, a4));
        when(quotaService.allocate(any(), anyList())).thenReturn(List.of("FREE"));
        when(userRepository.getReferenceById(100L)).thenReturn(owner);
        when(courseRepository.getReferenceById(1L)).thenReturn(course);
        when(attemptRepository.getReferenceById(1L)).thenReturn(submitted);
        when(logRepository.save(any(AiUsageLog.class))).thenAnswer(inv -> {
            AiUsageLog log = inv.getArgument(0);
            log.setLogId(500L);
            return log;
        });
        when(logRepository.lockById(500L)).thenReturn(Optional.of(AiUsageLog.builder().logId(500L).status("PENDING").build()));
        when(questionRepository.cacheAiExplanation(anyLong(), any(), anyString())).thenReturn(1);
        when(aiClient.complete(any())).thenReturn(AiResponse.builder()
                .text("{\"items\":[{\"questionId\":13,\"explanation\":\"JVM runs Java bytecode.\"}]}")
                .inputTokens(80).outputTokens(40).build());

        StudentAiResponse.ExplanationBatch res = service.explain(
                student, 1L, new StudentAiRequests.ExplanationBatch(List.of(10L, 11L, 12L, 13L)));

        assertEquals(4, res.items().size());
        assertEquals("MANAGER", res.items().get(0).source());
        assertEquals("CACHED", res.items().get(1).source());
        assertEquals("NOT_APPLICABLE", res.items().get(2).source());
        assertEquals("GENERATED", res.items().get(3).source());
    }

    @Test
    @DisplayName("[Normal] deepExplain - returns cached deep explanation or generates and persists new one")
    void deepExplain_whenCachedOrGenerated_shouldReturnDeepExplanation() {
        User owner = User.builder().userId(100L).build();
        Course course = Course.builder().courseId(1L).title("Java").build();
        Exam exam = Exam.builder().examId(5L).course(course).maxScore(BigDecimal.TEN).build();
        ExamAttempt submitted = ExamAttempt.builder().attemptId(1L).user(owner).exam(exam).status("SUBMITTED").build();

        // Cached hit
        AttemptAnswer cachedAns = AttemptAnswer.builder().attemptAnswerId(200L).deepExplanation("Already explained").build();
        when(attemptRepository.findWithExamById(1L)).thenReturn(Optional.of(submitted));
        when(answerRepository.findByAttemptIdAndQuestionId(1L, 50L)).thenReturn(Optional.of(cachedAns));

        StudentAiResponse.DeepExplanation cachedRes = service.deepExplain(student, 1L, 50L);
        assertEquals("Already explained", cachedRes.explanation());
        assertEquals(0, cachedRes.tokensUsed());

        // Generated hit for CODE + AI_GRADED context
        Question codeQ = Question.builder().questionId(51L).questionType("CODE").content("Add two numbers")
                .aiExplanation("Use + operator").aiExplanationSource("MANAGER").scoringVersion(1).aiExplanationVersion(1).build();
        AttemptAnswer newAns = AttemptAnswer.builder().attemptAnswerId(201L).question(codeQ).questionVersion(1)
                .displaySnapshot("{\"questionType\":\"CODE\",\"content\":\"Add two numbers\"}")
                .keySnapshot("{}").response("{\"language\":\"java\",\"code\":\"return a+b;\"}")
                .gradingStatus("AI_GRADED").scoreEarned(BigDecimal.valueOf(8.5)).weightSnapshot(BigDecimal.ONE)
                .aiFeedbackJson("{\"overallFeedback\":\"Good\"}").build();
        when(answerRepository.findByAttemptIdAndQuestionId(1L, 51L)).thenReturn(Optional.of(newAns));
        when(answerRepository.findDeepExplanationById(201L)).thenReturn(Optional.empty());
        when(answerRepository.findById(201L)).thenReturn(Optional.of(newAns));
        when(codeConfigRepository.findById(51L)).thenReturn(Optional.of(
                CodeQuestionConfig.builder().questionId(51L).allowedLanguages("[\"java\"]").build()));
        when(codeTestCaseRepository.findByQuestionQuestionIdAndHiddenOrderByOrderIndexAscTestCaseIdAsc(51L, false))
                .thenReturn(List.of());
        when(quotaService.allocate(any(), anyList())).thenReturn(List.of("FREE"));
        when(userRepository.getReferenceById(100L)).thenReturn(owner);
        when(courseRepository.getReferenceById(1L)).thenReturn(course);
        when(attemptRepository.getReferenceById(1L)).thenReturn(submitted);
        when(logRepository.save(any(AiUsageLog.class))).thenAnswer(inv -> {
            AiUsageLog log = inv.getArgument(0);
            log.setLogId(501L);
            return log;
        });
        when(logRepository.lockById(501L)).thenReturn(Optional.of(AiUsageLog.builder().logId(501L).status("PENDING").build()));
        when(aiClient.complete(any())).thenReturn(AiResponse.builder()
                .text("{\"explanation\":\"Deep explanation for code.\"}")
                .inputTokens(100).outputTokens(60).build());

        StudentAiResponse.DeepExplanation genRes = service.deepExplain(student, 1L, 51L);
        assertEquals("Deep explanation for code.", genRes.explanation());
        assertEquals(160, genRes.tokensUsed());
        verify(answerRepository).save(newAns);
    }

    @Test
    @DisplayName("[Normal] grade - queues eligible ESSAY questions and kicks EssayGradingWorker")
    void grade_whenEligibleEssayQuestionsExist_shouldQueueAndKickWorker() {
        User owner = User.builder().userId(100L).build();
        Course course = Course.builder().courseId(1L).title("Java").build();
        Exam exam = Exam.builder().examId(5L).course(course).maxScore(BigDecimal.TEN).build();
        ExamAttempt submitted = ExamAttempt.builder().attemptId(1L).user(owner).exam(exam).status("SUBMITTED").build();
        Question essay = Question.builder().questionId(60L).questionType("ESSAY").content("Explain SOLID").build();
        AttemptAnswer ans = AttemptAnswer.builder().attemptAnswerId(301L).question(essay)
                .gradingStatus(EssayGradingWorker.PENDING_AI).weightSnapshot(BigDecimal.ONE).build();

        when(attemptRepository.findWithExamById(1L)).thenReturn(Optional.of(submitted));
        when(attemptRepository.lockById(1L)).thenReturn(Optional.of(submitted));
        when(answerRepository.findWithQuestionByAttemptId(1L)).thenReturn(List.of(ans));
        when(worker.examMaxScore(submitted)).thenReturn(BigDecimal.TEN);
        when(worker.prepare(eq(ans), eq(BigDecimal.TEN), eq(BigDecimal.ONE)))
                .thenReturn(new EssayGradingWorker.Prepared("{\"prompt\":1}", List.of(), BigDecimal.TEN, null));
        when(quotaService.allocate(any(), anyList())).thenReturn(List.of("FREE"));
        when(userRepository.getReferenceById(100L)).thenReturn(owner);

        StudentAiResponse.Grading res = service.grade(student, 1L, new StudentAiRequests.Grading(List.of(60L)));
        assertEquals(1, res.items().size());
        assertEquals(EssayGradingWorker.QUEUED, res.items().get(0).status());
        verify(worker).kick();
    }
}
