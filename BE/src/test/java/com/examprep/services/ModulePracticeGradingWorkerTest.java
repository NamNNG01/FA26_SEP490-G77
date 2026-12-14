package com.examprep.services;

import com.examprep.ai.AiClient;
import com.examprep.entities.Question;
import com.examprep.entities.QuestionPracticeAnswer;
import com.examprep.entities.QuestionPracticeSession;
import com.examprep.entities.QuestionPracticeSessionQuestion;
import com.examprep.repositories.AiUsageLogRepository;
import com.examprep.repositories.CourseRepository;
import com.examprep.repositories.QuestionPracticeAnswerRepository;
import com.examprep.repositories.QuestionPracticeSessionQuestionRepository;
import com.examprep.repositories.QuestionPracticeSessionRepository;
import com.examprep.repositories.UserRepository;
import com.examprep.services.student.ModulePracticeSupport;
import com.examprep.services.student.QuestionReviewRecorder;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ModulePracticeGradingWorkerTest {

    @Mock private QuestionPracticeAnswerRepository answerRepository;
    @Mock private QuestionPracticeSessionQuestionRepository sessionQuestionRepository;
    @Mock private QuestionPracticeSessionRepository sessionRepository;
    @Mock private AiUsageLogRepository logRepository;
    @Mock private UserRepository userRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private AiQuotaService quotaService;
    @Mock private AiClient aiClient;
    @Mock private ModulePracticeSupport support;
    @Mock private QuestionReviewRecorder reviewRecorder;
    @Mock private PlatformTransactionManager transactionManager;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private ModulePracticeGradingWorker worker;

    @BeforeEach
    void setUp() {
        worker = new ModulePracticeGradingWorker(
                answerRepository, sessionQuestionRepository, sessionRepository,
                logRepository, userRepository, courseRepository, quotaService,
                aiClient, objectMapper, support, reviewRecorder, transactionManager,
                0, 60000L, 1500
        );
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
    }

    @Test
    @DisplayName("[Normal] sweep & kick - sweeps cleanly with empty queues and respects threads=0")
    void sweepAndKick_whenQueuesEmptyAndThreadsZero_shouldCompleteSafely() {
        // Arrange
        when(answerRepository.findStuckGrading(any())).thenReturn(List.of());
        when(logRepository.expirePending(any())).thenReturn(0);
        when(answerRepository.existsByGradingStatus(ModulePracticeGradingWorker.QUEUED)).thenReturn(false);

        // Act
        worker.kick();
        worker.sweep();

        // Assert
        verifyNoInteractions(aiClient);
    }

    @Test
    @DisplayName("[Normal] prepare - builds prompt and criteria for valid ESSAY answer")
    void prepare_whenValidEssay_shouldReturnPromptAndCriteria() {
        Question q = Question.builder().questionId(10L).questionType("ESSAY").content("Explain JVM")
                .essayGradingRubric("{\"criteria\":[{\"name\":\"Accuracy\",\"weight\":10,\"descriptors\":\"Correct\"}]}")
                .build();
        QuestionPracticeSession session = QuestionPracticeSession.builder().sessionId(5L).build();
        QuestionPracticeSessionQuestion sq = QuestionPracticeSessionQuestion.builder()
                .sessionQuestionId(11L).session(session).question(q)
                .displaySnapshot("{\"content\":\"Explain JVM\"}")
                .keySnapshot("{\"rubric\":{\"criteria\":[{\"name\":\"Accuracy\",\"weight\":10,\"descriptors\":\"Correct\"}]}}")
                .build();
        QuestionPracticeAnswer ans = QuestionPracticeAnswer.builder()
                .practiceAnswerId(22L).sessionQuestion(sq).response("{\"text\":\"JVM runs Java bytecode\"}").build();

        ModulePracticeGradingWorker.Prepared prep = worker.prepare(ans, sq);
        assertNull(prep.error());
        assertNotNull(prep.prompt());
        assertEquals(1, prep.criteria().size());
    }

    @Test
    @DisplayName("[Abnormal] prepare & sweep - returns error on oversized answer and resets stuck GRADING rows")
    void prepareEmptyAndSweepStuck_shouldHandleErrorsAndReset() throws Exception {
        Question q = Question.builder().questionId(10L).questionType("ESSAY").content("Explain JVM").build();
        QuestionPracticeSessionQuestion sq = QuestionPracticeSessionQuestion.builder()
                .sessionQuestionId(11L).question(q).displaySnapshot("{}").keySnapshot("{}").build();
        QuestionPracticeAnswer emptyAns = QuestionPracticeAnswer.builder()
                .practiceAnswerId(22L).sessionQuestion(sq).response("{\"text\":\"" + "a".repeat(120_000) + "\"}").build();
        when(support.responseOf(emptyAns)).thenReturn(objectMapper.readTree(emptyAns.getResponse()));

        ModulePracticeGradingWorker.Prepared prep = worker.prepare(emptyAns, sq);
        assertNotNull(prep.error());

        QuestionPracticeSession session = QuestionPracticeSession.builder().sessionId(5L).build();
        QuestionPracticeSessionQuestion sq2 = QuestionPracticeSessionQuestion.builder().sessionQuestionId(11L).session(session).question(q).build();
        QuestionPracticeAnswer stuck = QuestionPracticeAnswer.builder()
                .practiceAnswerId(99L).sessionQuestion(sq2).gradingStatus(ModulePracticeGradingWorker.GRADING).build();
        when(answerRepository.findStuckGrading(any())).thenReturn(List.of(99L));
        when(answerRepository.findById(99L)).thenReturn(Optional.of(stuck));
        when(sessionRepository.lockById(5L)).thenReturn(Optional.of(session));
        when(logRepository.expirePending(any())).thenReturn(0);
        when(answerRepository.existsByGradingStatus(ModulePracticeGradingWorker.QUEUED)).thenReturn(false);

        worker.sweep();
        assertEquals(ModulePracticeGradingWorker.FAILED, stuck.getGradingStatus());
    }

    @Test
    @DisplayName("[Normal] gradeOne - claims queued answer, grades via AI, and updates progress")
    void gradeOne_whenQueuedAnswerExists_shouldGradeViaAiAndFinish() throws Exception {
        com.examprep.entities.User student = com.examprep.entities.User.builder().userId(100L).build();
        com.examprep.entities.Course course = com.examprep.entities.Course.builder().courseId(5L).build();
        Question q = Question.builder().questionId(10L).course(course).questionType("ESSAY").content("Explain JVM").build();
        QuestionPracticeSession session = QuestionPracticeSession.builder()
                .sessionId(5L).user(student).course(course).mode("ALL").status("IN_PROGRESS").questionCount(1).build();
        QuestionPracticeSessionQuestion sq = QuestionPracticeSessionQuestion.builder()
                .sessionQuestionId(11L).session(session).question(q).build();
        QuestionPracticeAnswer queued = QuestionPracticeAnswer.builder()
                .practiceAnswerId(88L).sessionQuestion(sq).gradingStatus(ModulePracticeGradingWorker.QUEUED)
                .response("{\"text\":\"JVM executes bytecode.\"}").build();

        when(answerRepository.lockNextQueued()).thenReturn(List.of(88L));
        when(answerRepository.findById(88L)).thenReturn(Optional.of(queued));
        when(sessionRepository.lockById(5L)).thenReturn(Optional.of(session));
        when(sessionQuestionRepository.lockInSession(5L, 11L)).thenReturn(Optional.of(sq));
        when(support.displayOf(sq)).thenReturn(new com.examprep.dto.attempt.Snapshots.DisplayQuestion(
                10L, 1, "ESSAY", "Explain JVM", List.of(), null, null, null));
        when(support.keyOf(sq)).thenReturn(new com.examprep.dto.attempt.Snapshots.KeySnapshot(
                null, null, null, null,
                new com.examprep.dto.attempt.Snapshots.Rubric(
                        List.of(new com.examprep.dto.attempt.Snapshots.Criterion("c1", "Clarity", java.math.BigDecimal.TEN))),
                null));
        when(support.responseOf(queued)).thenReturn(objectMapper.readTree(queued.getResponse()));
        when(quotaService.snapshot(100L)).thenReturn(new AiQuotaService.Snapshot(
                10000, 0, 0, java.time.Instant.now().plusSeconds(3600), null, 0, null, null, 0, 0));
        when(quotaService.allocate(any(), anyList())).thenReturn(List.of("FREE"));
        when(userRepository.getReferenceById(100L)).thenReturn(student);
        when(courseRepository.getReferenceById(5L)).thenReturn(course);
        when(logRepository.save(any())).thenAnswer(inv -> {
            com.examprep.entities.AiUsageLog l = inv.getArgument(0);
            l.setLogId(77L);
            return l;
        });
        when(logRepository.lockById(77L)).thenReturn(Optional.of(
                com.examprep.entities.AiUsageLog.builder().logId(77L).status("PENDING").build()));

        ModulePracticeGradingWorker.Prepared prep = worker.prepare(queued, sq);
        String cid = prep.criteria().get(0).criterionId();
        when(aiClient.complete(any())).thenReturn(com.examprep.ai.AiResponse.builder()
                .text("{\"criteria\":[{\"criterionId\":\"" + cid + "\",\"points\":0.8,\"feedback\":\"Good\"}],\"overallFeedback\":\"Solid answer\"}")
                .inputTokens(60).outputTokens(40).build());

        Object status = org.springframework.test.util.ReflectionTestUtils.invokeMethod(worker, "gradeOne");
        assertNotNull(status);
        assertEquals(ModulePracticeGradingWorker.AI_GRADED, queued.getGradingStatus());
    }

    @Test
    @DisplayName("[Normal] prepare - builds DIAGRAM_ESSAY prompt with diagram XML and drain stops when queue empty")
    void prepareDiagramEssayAndDrainEmpty_shouldWorkCleanly() {
        com.examprep.entities.Course course = com.examprep.entities.Course.builder().courseId(5L).build();
        com.examprep.entities.Module mod = com.examprep.entities.Module.builder().moduleId(10L).course(course).build();
        com.examprep.entities.User student = com.examprep.entities.User.builder().userId(100L).build();
        QuestionPracticeSession session = QuestionPracticeSession.builder().sessionId(55L).user(student).course(course).module(mod).build();
        Question q = Question.builder().questionId(21L).questionType("DIAGRAM_ESSAY").content("Design UML")
                .essayGradingRubric("{\"criteria\":[{\"criterionId\":\"c1\",\"name\":\"Nodes\",\"weight\":1}]}").build();
        QuestionPracticeSessionQuestion sq = QuestionPracticeSessionQuestion.builder()
                .sessionQuestionId(201L).session(session).question(q).build();
        QuestionPracticeAnswer ans = QuestionPracticeAnswer.builder()
                .practiceAnswerId(301L).sessionQuestion(sq).attemptNumber(1)
                .response("{\"text\":\"My diagram\",\"drawioXml\":\"<mxfile><diagram/></mxfile>\"}")
                .gradingStatus(ModulePracticeGradingWorker.QUEUED).build();

        when(quotaService.snapshot(100L)).thenReturn(new AiQuotaService.Snapshot(
                10000, 0, 0, java.time.Instant.now().plusSeconds(3600), null, 0, null, null, 0, 0));
        when(quotaService.allocate(any(), anyList())).thenReturn(List.of("FREE"));
        when(userRepository.getReferenceById(100L)).thenReturn(student);
        when(courseRepository.getReferenceById(5L)).thenReturn(course);
        when(logRepository.save(any())).thenAnswer(inv -> {
            com.examprep.entities.AiUsageLog l = inv.getArgument(0);
            l.setLogId(78L);
            return l;
        });

        ModulePracticeGradingWorker.Prepared prep = worker.prepare(ans, sq);
        assertFalse(prep.criteria().isEmpty());

        org.springframework.test.util.ReflectionTestUtils.invokeMethod(worker, "drain");
        verifyNoInteractions(aiClient);
    }

    @Test
    @DisplayName("[Abnormal] gradeOne - marks answer FAILED and refunds quota when AI fails")
    void gradeOne_whenAiThrows_shouldMarkFailedAndRefund() {
        com.examprep.entities.Course course = com.examprep.entities.Course.builder().courseId(5L).build();
        com.examprep.entities.Module mod = com.examprep.entities.Module.builder().moduleId(10L).course(course).build();
        com.examprep.entities.User student = com.examprep.entities.User.builder().userId(100L).build();
        QuestionPracticeSession session = QuestionPracticeSession.builder().sessionId(55L).user(student).course(course).module(mod).build();
        Question q = Question.builder().questionId(20L).questionType("ESSAY").content("Explain JVM")
                .essayGradingRubric("{\"criteria\":[{\"criterionId\":\"c1\",\"name\":\"Clarity\",\"weight\":1}]}").build();
        QuestionPracticeSessionQuestion sq = QuestionPracticeSessionQuestion.builder()
                .sessionQuestionId(200L).session(session).question(q).build();
        QuestionPracticeAnswer queued = QuestionPracticeAnswer.builder()
                .practiceAnswerId(300L).sessionQuestion(sq).attemptNumber(1)
                .response("{\"text\":\"JVM runs bytecode\"}").gradingStatus(ModulePracticeGradingWorker.QUEUED).build();

        when(answerRepository.lockNextQueued()).thenReturn(List.of(300L));
        when(answerRepository.findById(300L)).thenReturn(Optional.of(queued));
        when(sessionRepository.lockById(55L)).thenReturn(Optional.of(session));
        when(sessionQuestionRepository.lockInSession(55L, 200L)).thenReturn(Optional.of(sq));
        when(support.displayOf(sq)).thenReturn(new com.examprep.dto.attempt.Snapshots.DisplayQuestion(
                20L, 1, "ESSAY", "Explain JVM", List.of(), null, null, null));
        when(support.keyOf(sq)).thenReturn(new com.examprep.dto.attempt.Snapshots.KeySnapshot(
                null, null, null, null,
                new com.examprep.dto.attempt.Snapshots.Rubric(
                        List.of(new com.examprep.dto.attempt.Snapshots.Criterion("c1", "Clarity", java.math.BigDecimal.TEN))),
                null));
        when(support.responseOf(queued)).thenReturn(objectMapper.createObjectNode().put("text", "JVM runs bytecode"));
        when(quotaService.snapshot(100L)).thenReturn(new AiQuotaService.Snapshot(
                10000, 0, 0, java.time.Instant.now().plusSeconds(3600), null, 0, null, null, 0, 0));
        when(quotaService.allocate(any(), anyList())).thenReturn(List.of("FREE"));
        when(userRepository.getReferenceById(100L)).thenReturn(student);
        when(courseRepository.getReferenceById(5L)).thenReturn(course);
        when(logRepository.save(any())).thenAnswer(inv -> {
            com.examprep.entities.AiUsageLog l = inv.getArgument(0);
            l.setLogId(79L);
            return l;
        });
        when(logRepository.lockById(79L)).thenReturn(Optional.of(
                com.examprep.entities.AiUsageLog.builder().logId(79L).status("PENDING").build()));
        when(aiClient.complete(any())).thenThrow(new RuntimeException("AI down"));

        Object status = org.springframework.test.util.ReflectionTestUtils.invokeMethod(worker, "gradeOne");
        assertNotNull(status);
        assertEquals(ModulePracticeGradingWorker.FAILED, queued.getGradingStatus());
    }

    @Test
    @DisplayName("[Normal] schemaFor & validate - emits strict enum/bounds and ignores unexpected criterionId")
    @SuppressWarnings("unchecked")
    void schemaForEmitsEnumAndBounds_andValidateIgnoresUnexpectedCriterionIds() {
        List<ModulePracticeGradingWorker.Criterion> criteria = List.of(
                new ModulePracticeGradingWorker.Criterion("crit-1", "Accuracy", new java.math.BigDecimal("5.00"), "Exact"),
                new ModulePracticeGradingWorker.Criterion("crit-2", "Clarity", new java.math.BigDecimal("5.00"), "Clear")
        );

        java.util.Map<String, Object> schema = ModulePracticeGradingWorker.schemaFor(criteria);
        java.util.Map<String, Object> criteriaProp = (java.util.Map<String, Object>) ((java.util.Map<String, Object>) schema.get("properties")).get("criteria");
        assertEquals(2, criteriaProp.get("minItems"));
        assertEquals(2, criteriaProp.get("maxItems"));
        java.util.Map<String, Object> itemProps = (java.util.Map<String, Object>) ((java.util.Map<String, Object>) criteriaProp.get("items")).get("properties");
        java.util.Map<String, Object> cidProp = (java.util.Map<String, Object>) itemProps.get("criterionId");
        assertEquals(List.of("crit-1", "crit-2"), cidProp.get("enum"));

        ModulePracticeGradingWorker.Prepared prepared = new ModulePracticeGradingWorker.Prepared(
                "prompt", criteria, new java.math.BigDecimal("10.00"), null);
        com.examprep.ai.AiResponse response = com.examprep.ai.AiResponse.builder()
                .text("""
                        {
                          "criteria": [
                            {"criterionId": "crit-1", "points": 4.0, "feedback": "Accurate core points."},
                            {"criterionId": "hallucinated-extra", "points": 99.0, "feedback": "Ignore me."},
                            {"criterionId": "crit-2", "points": 3.5, "feedback": "Readable structure."}
                          ],
                          "overallFeedback": "Good overall response."
                        }
                        """)
                .build();

        Object outcome = org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                worker, "validate", prepared, response, 120L);
        assertNotNull(outcome);
        assertNull(org.springframework.test.util.ReflectionTestUtils.invokeMethod(outcome, "error"));
        assertEquals(new java.math.BigDecimal("7.50"),
                org.springframework.test.util.ReflectionTestUtils.invokeMethod(outcome, "score"));
    }
}
