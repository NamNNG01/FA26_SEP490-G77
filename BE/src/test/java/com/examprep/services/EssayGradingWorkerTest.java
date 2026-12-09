package com.examprep.services;

import com.examprep.ai.AiClient;
import com.examprep.ai.AiRequest;
import com.examprep.ai.AiResponse;
import com.examprep.entities.AttemptAnswer;
import com.examprep.entities.Exam;
import com.examprep.entities.ExamAttempt;
import com.examprep.entities.Question;
import com.examprep.entities.User;
import com.examprep.repositories.AiUsageLogRepository;
import com.examprep.repositories.AttemptAnswerRepository;
import com.examprep.repositories.ExamAttemptRepository;
import com.examprep.repositories.NotificationRepository;
import com.examprep.repositories.UserNotificationRepository;
import com.examprep.services.student.QuestionReviewRecorder;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class EssayGradingWorkerTest {

    @Mock private AttemptAnswerRepository answerRepository;
    @Mock private ExamAttemptRepository attemptRepository;
    @Mock private AiUsageLogRepository logRepository;
    @Mock private NotificationRepository notificationRepository;
    @Mock private UserNotificationRepository userNotificationRepository;
    @Mock private AiQuotaService quotaService;
    @Mock private AiClient aiClient;
    @Mock private PlatformTransactionManager transactionManager;
    @Mock private QuestionReviewRecorder reviewRecorder;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private EssayGradingWorker worker;

    @BeforeEach
    void setUp() {
        worker = new EssayGradingWorker(
                answerRepository, attemptRepository, logRepository,
                notificationRepository, userNotificationRepository, quotaService,
                aiClient, objectMapper, transactionManager, reviewRecorder,
                0, 60000L
        );
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
    }

    @Test
    @DisplayName("[Normal] questionMaxPoints - computes proportional question max points")
    void questionMaxPoints_whenValidWeights_shouldReturnProportionalScore() {
        // Act
        BigDecimal maxPts = EssayGradingWorker.questionMaxPoints(
                new BigDecimal("2"), new BigDecimal("10"), new BigDecimal("10")
        );

        // Assert
        assertEquals(0, new BigDecimal("2.0000").compareTo(maxPts));
    }

    @Test
    @DisplayName("[Normal] sweep & kick - sweeps cleanly with empty queues and respects threads=0")
    void sweepAndKick_whenQueuesEmptyAndThreadsZero_shouldCompleteSafely() {
        // Arrange
        when(answerRepository.findStuckGrading(any())).thenReturn(List.of());
        when(logRepository.expirePending(any())).thenReturn(0);
        when(answerRepository.existsByGradingStatus(EssayGradingWorker.QUEUED)).thenReturn(false);

        // Act
        worker.kick();
        worker.sweep();
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(worker, "drain");

        // Assert
        verifyNoInteractions(aiClient);
    }

    @Test
    @DisplayName("[Normal] prepare - builds prompt and detects oversized ESSAY submission")
    void prepare_whenValidOrOversizedEssay_shouldBuildPromptOrReturnError() {
        Question q = Question.builder().questionId(10L).questionType("ESSAY").content("Explain OOP").build();
        AttemptAnswer valid = AttemptAnswer.builder().attemptAnswerId(1L).question(q)
                .displaySnapshot("{\"content\":\"Explain OOP\"}")
                .keySnapshot("{\"rubric\":{\"criteria\":[{\"name\":\"Clarity\",\"weight\":10,\"descriptors\":\"Clear\"}]}}")
                .response("{\"text\":\"OOP uses encapsulation, inheritance, polymorphism.\"}")
                .weightSnapshot(BigDecimal.ONE).build();

        EssayGradingWorker.Prepared prep = worker.prepare(valid, BigDecimal.TEN, BigDecimal.ONE);
        assertNull(prep.error());
        assertNotNull(prep.prompt());
        assertEquals(1, prep.criteria().size());

        AttemptAnswer tooLong = AttemptAnswer.builder().attemptAnswerId(2L).question(q)
                .displaySnapshot("{}").keySnapshot("{}")
                .response("{\"text\":\"" + "a".repeat(120_000) + "\"}")
                .weightSnapshot(BigDecimal.ONE).build();
        EssayGradingWorker.Prepared over = worker.prepare(tooLong, BigDecimal.TEN, BigDecimal.ONE);
        assertEquals(EssayGradingWorker.TEXT_TOO_LONG, over.error());

        // DIAGRAM_ESSAY with drawioXml
        Question dq = Question.builder().questionId(11L).questionType("DIAGRAM_ESSAY").content("Draw architecture").build();
        AttemptAnswer diagAns = AttemptAnswer.builder().attemptAnswerId(3L).question(dq)
                .displaySnapshot("{\"content\":\"Draw architecture\"}")
                .keySnapshot("{\"rubric\":{\"criteria\":[{\"name\":\"Layout\",\"weight\":10}]}}")
                .response("{\"text\":\"Uses microservices\",\"drawioXml\":\"<mxfile><diagram/></mxfile>\"}")
                .weightSnapshot(BigDecimal.ONE).build();
        EssayGradingWorker.Prepared diagPrep = worker.prepare(diagAns, BigDecimal.TEN, BigDecimal.ONE);
        assertNull(diagPrep.error());
        assertNotNull(diagPrep.prompt());
    }

    @Test
    @DisplayName("[Normal] gradeNext - claims queued answer, calls AI, and marks AI_GRADED")
    void gradeNext_whenQueuedAnswerExists_shouldGradeViaAi() {
        User student = User.builder().userId(100L).build();
        Exam exam = Exam.builder().examId(5L).maxScore(BigDecimal.TEN).build();
        ExamAttempt attempt = ExamAttempt.builder().attemptId(1L).user(student).exam(exam).status("SUBMITTED").build();
        Question q = Question.builder().questionId(10L).questionType("ESSAY").content("Explain OOP").build();
        AttemptAnswer queued = AttemptAnswer.builder().attemptAnswerId(50L).attempt(attempt).question(q)
                .gradingStatus(EssayGradingWorker.QUEUED)
                .displaySnapshot("{\"content\":\"Explain OOP\"}")
                .keySnapshot("{\"rubric\":{\"criteria\":[{\"name\":\"Clarity\",\"weight\":10,\"descriptors\":\"Clear\"}]}}")
                .response("{\"text\":\"OOP is object-oriented.\"}")
                .weightSnapshot(BigDecimal.ONE).build();

        when(answerRepository.lockNextQueued()).thenReturn(List.of(50L));
        when(answerRepository.findWithQuestionById(50L)).thenReturn(Optional.of(queued));
        when(answerRepository.findById(50L)).thenReturn(Optional.of(queued));
        when(answerRepository.sumWeightByAttemptId(1L)).thenReturn(BigDecimal.ONE);
        when(logRepository.findFirstByAttemptAnswerIdAndStatusOrderByLogIdDesc(50L, "PENDING")).thenReturn(Optional.empty());
        String cid = worker.prepare(queued, BigDecimal.TEN, BigDecimal.ONE).criteria().get(0).criterionId();
        when(aiClient.complete(any())).thenReturn(com.examprep.ai.AiResponse.builder()
                .text("{\"criteria\":[{\"criterionId\":\"" + cid + "\",\"points\":8.0,\"feedback\":\"Good\"}],\"overallFeedback\":\"Well explained\"}")
                .inputTokens(80).outputTokens(50).build());
        when(attemptRepository.lockById(1L)).thenReturn(Optional.of(attempt));
        when(answerRepository.findWithQuestionByAttemptId(1L)).thenReturn(List.of(queued));

        assertTrue(worker.gradeNext());
        assertEquals(EssayGradingWorker.AI_GRADED, queued.getGradingStatus());
        assertEquals(0, new BigDecimal("8.00").compareTo(queued.getScoreEarned()));
    }

    @Test
    @DisplayName("[Normal] validate - ignores extra overallFeedback item inside criteria array")
    @SuppressWarnings("unchecked")
    void validate_ignoresExtraOverallFeedbackInCriteriaArray() {
        User student = User.builder().userId(100L).build();
        Exam exam = Exam.builder().examId(5L).maxScore(BigDecimal.TEN).build();
        ExamAttempt attempt = ExamAttempt.builder().attemptId(1L).user(student).exam(exam).status("SUBMITTED").build();
        Question q = Question.builder().questionId(10L).questionType("DIAGRAM").content("Draw ERD").build();
        String keySnapshot = """
                {"rubric":{"criteria":[
                  {"criterionId":"c1","name":"Entities","weight":5},
                  {"criterionId":"c2","name":"Relationships","weight":5}
                ]}}""";
        AttemptAnswer queued = AttemptAnswer.builder().attemptAnswerId(51L).attempt(attempt).question(q)
                .gradingStatus(EssayGradingWorker.QUEUED)
                .displaySnapshot("{\"content\":\"Draw ERD\"}")
                .keySnapshot(keySnapshot)
                .response("{\"drawioXml\":\"<mxfile><diagram/></mxfile>\"}")
                .weightSnapshot(BigDecimal.ONE).build();

        when(answerRepository.lockNextQueued()).thenReturn(List.of(51L));
        when(answerRepository.findWithQuestionById(51L)).thenReturn(Optional.of(queued));
        when(answerRepository.findById(51L)).thenReturn(Optional.of(queued));
        when(answerRepository.sumWeightByAttemptId(1L)).thenReturn(BigDecimal.ONE);
        when(logRepository.findFirstByAttemptAnswerIdAndStatusOrderByLogIdDesc(51L, "PENDING")).thenReturn(Optional.empty());
        when(attemptRepository.lockById(1L)).thenReturn(Optional.of(attempt));
        when(answerRepository.findByAttempt_AttemptId(1L)).thenReturn(List.of(queued));

        String payload = """
                {
                  "criteria": [
                    {"criterionId": "c1", "points": 3.0, "feedback": "Entities mostly present."},
                    {"criterionId": "c2", "points": 4.0, "feedback": "Relationships look good."},
                    {"criterionId": "overallFeedback", "points": 0.0, "feedback": "Extra stray item."}
                  ],
                  "overallFeedback": "Solid attempt overall."
                }""";
        when(aiClient.complete(any())).thenReturn(AiResponse.builder()
                .text(payload).inputTokens(100).outputTokens(60).build());

        assertTrue(worker.gradeNext());
        assertEquals(EssayGradingWorker.AI_GRADED, queued.getGradingStatus());
        assertEquals(0, new BigDecimal("7.00").compareTo(queued.getScoreEarned()));

        ArgumentCaptor<AiRequest> reqCaptor = ArgumentCaptor.forClass(AiRequest.class);
        verify(aiClient).complete(reqCaptor.capture());
        Map<String, Object> schema = reqCaptor.getValue().getResponseSchema();
        assertNotNull(schema);
        Map<String, Object> props = (Map<String, Object>) schema.get("properties");
        Map<String, Object> criteriaSchema = (Map<String, Object>) props.get("criteria");
        assertEquals(2, criteriaSchema.get("minItems"));
        assertEquals(2, criteriaSchema.get("maxItems"));
        Map<String, Object> itemProps = (Map<String, Object>) ((Map<String, Object>) criteriaSchema.get("items")).get("properties");
        Map<String, Object> cidSchema = (Map<String, Object>) itemProps.get("criterionId");
        assertEquals(List.of("c1", "c2"), cidSchema.get("enum"));
    }

    @Test
    @DisplayName("[Abnormal] validate - rejects missing or duplicate expected criterion")
    void validate_rejectsMissingOrDuplicateExpectedCriterion() {
        User student = User.builder().userId(100L).build();
        Exam exam = Exam.builder().examId(5L).maxScore(BigDecimal.TEN).build();
        ExamAttempt attempt = ExamAttempt.builder().attemptId(1L).user(student).exam(exam).status("SUBMITTED").build();
        Question q = Question.builder().questionId(10L).questionType("ESSAY").content("Explain OOP").build();
        String keySnapshot = """
                {"rubric":{"criteria":[
                  {"criterionId":"c1","name":"Part 1","weight":5},
                  {"criterionId":"c2","name":"Part 2","weight":5}
                ]}}""";

        // (a) Missing c2
        AttemptAnswer missingAns = AttemptAnswer.builder().attemptAnswerId(52L).attempt(attempt).question(q)
                .gradingStatus(EssayGradingWorker.QUEUED)
                .displaySnapshot("{\"content\":\"Explain OOP\"}")
                .keySnapshot(keySnapshot)
                .response("{\"text\":\"Answer\"}")
                .weightSnapshot(BigDecimal.ONE).build();
        when(answerRepository.lockNextQueued()).thenReturn(List.of(52L));
        when(answerRepository.findWithQuestionById(52L)).thenReturn(Optional.of(missingAns));
        when(answerRepository.findById(52L)).thenReturn(Optional.of(missingAns));
        when(answerRepository.sumWeightByAttemptId(1L)).thenReturn(BigDecimal.ONE);
        when(logRepository.findFirstByAttemptAnswerIdAndStatusOrderByLogIdDesc(52L, "PENDING")).thenReturn(Optional.empty());
        when(attemptRepository.lockById(1L)).thenReturn(Optional.of(attempt));
        when(answerRepository.findByAttempt_AttemptId(1L)).thenReturn(List.of(missingAns));
        when(aiClient.complete(any())).thenReturn(AiResponse.builder()
                .text("{\"criteria\":[{\"criterionId\":\"c1\",\"points\":3.0,\"feedback\":\"Good\"}],\"overallFeedback\":\"Ok\"}")
                .build());

        assertTrue(worker.gradeNext());
        assertEquals(EssayGradingWorker.FAILED, missingAns.getGradingStatus());
        assertEquals(EssayGradingWorker.AI_INVALID_OUTPUT, missingAns.getGradingError());

        // (b) Duplicate c1 even when c2 is present
        AttemptAnswer dupAns = AttemptAnswer.builder().attemptAnswerId(53L).attempt(attempt).question(q)
                .gradingStatus(EssayGradingWorker.QUEUED)
                .displaySnapshot("{\"content\":\"Explain OOP\"}")
                .keySnapshot(keySnapshot)
                .response("{\"text\":\"Answer\"}")
                .weightSnapshot(BigDecimal.ONE).build();
        when(answerRepository.lockNextQueued()).thenReturn(List.of(53L));
        when(answerRepository.findWithQuestionById(53L)).thenReturn(Optional.of(dupAns));
        when(answerRepository.findById(53L)).thenReturn(Optional.of(dupAns));
        when(logRepository.findFirstByAttemptAnswerIdAndStatusOrderByLogIdDesc(53L, "PENDING")).thenReturn(Optional.empty());
        when(answerRepository.findByAttempt_AttemptId(1L)).thenReturn(List.of(dupAns));
        when(aiClient.complete(any())).thenReturn(AiResponse.builder()
                .text("{\"criteria\":[{\"criterionId\":\"c1\",\"points\":3.0,\"feedback\":\"Good\"},{\"criterionId\":\"c1\",\"points\":2.0,\"feedback\":\"Dup\"},{\"criterionId\":\"c2\",\"points\":4.0,\"feedback\":\"Fine\"}],\"overallFeedback\":\"Ok\"}")
                .build());

        assertTrue(worker.gradeNext());
        assertEquals(EssayGradingWorker.FAILED, dupAns.getGradingStatus());
        assertEquals(EssayGradingWorker.AI_INVALID_OUTPUT, dupAns.getGradingError());
    }

    @Test
    @DisplayName("[Normal] schemaFor - constrains criterionId enum and array bounds")
    @SuppressWarnings("unchecked")
    void schemaFor_constrainsCriterionIdEnumAndBounds() {
        Map<String, Object> schema = EssayGradingWorker.schemaFor(List.of(
                new EssayGradingWorker.Criterion("c1", "A", BigDecimal.ONE, null),
                new EssayGradingWorker.Criterion("c2", "B", BigDecimal.ONE, null)
        ));
        Map<String, Object> props = (Map<String, Object>) schema.get("properties");
        Map<String, Object> criteriaSchema = (Map<String, Object>) props.get("criteria");
        assertEquals(2, criteriaSchema.get("minItems"));
        assertEquals(2, criteriaSchema.get("maxItems"));
        Map<String, Object> itemProps = (Map<String, Object>) ((Map<String, Object>) criteriaSchema.get("items")).get("properties");
        Map<String, Object> cidSchema = (Map<String, Object>) itemProps.get("criterionId");
        assertEquals(List.of("c1", "c2"), cidSchema.get("enum"));

        Map<String, Object> emptySchema = EssayGradingWorker.schemaFor(List.of());
        Map<String, Object> emptyProps = (Map<String, Object>) emptySchema.get("properties");
        Map<String, Object> emptyCriteria = (Map<String, Object>) emptyProps.get("criteria");
        assertFalse(emptyCriteria.containsKey("minItems"));
        assertFalse(emptyCriteria.containsKey("maxItems"));
        Map<String, Object> emptyItemProps = (Map<String, Object>) ((Map<String, Object>) emptyCriteria.get("items")).get("properties");
        Map<String, Object> emptyCidSchema = (Map<String, Object>) emptyItemProps.get("criterionId");
        assertFalse(emptyCidSchema.containsKey("enum"));
    }
}
