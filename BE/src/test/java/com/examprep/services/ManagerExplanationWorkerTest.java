package com.examprep.services;

import com.examprep.ai.AiClient;
import com.examprep.ai.AiResponse;
import com.examprep.entities.AnswerOption;
import com.examprep.entities.Course;
import com.examprep.entities.ManagerExplanationJob;
import com.examprep.entities.ManagerExplanationJobItem;
import com.examprep.entities.Notification;
import com.examprep.entities.Question;
import com.examprep.entities.User;
import com.examprep.repositories.AnswerOptionRepository;
import com.examprep.repositories.CodeQuestionConfigRepository;
import com.examprep.repositories.CodeTestCaseRepository;
import com.examprep.repositories.ManagerExplanationJobItemRepository;
import com.examprep.repositories.ManagerExplanationJobRepository;
import com.examprep.repositories.NotificationRepository;
import com.examprep.repositories.QuestionRepository;
import com.examprep.repositories.UserNotificationRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ManagerExplanationWorkerTest {

    @Mock private ManagerExplanationJobRepository jobRepository;
    @Mock private ManagerExplanationJobItemRepository jobItemRepository;
    @Mock private QuestionRepository questionRepository;
    @Mock private AnswerOptionRepository answerOptionRepository;
    @Mock private CodeQuestionConfigRepository codeConfigRepository;
    @Mock private CodeTestCaseRepository codeTestCaseRepository;
    @Mock private NotificationRepository notificationRepository;
    @Mock private UserNotificationRepository userNotificationRepository;
    @Mock private ManagerAiQuotaService quotaService;
    @Mock private AiClient aiClient;
    @Mock private PlatformTransactionManager transactionManager;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private ManagerExplanationWorker worker;

    @BeforeEach
    void setUp() {
        worker = new ManagerExplanationWorker(
                jobRepository, jobItemRepository, questionRepository, answerOptionRepository,
                codeConfigRepository, codeTestCaseRepository, notificationRepository,
                userNotificationRepository, quotaService, aiClient, objectMapper, transactionManager
        );
        ReflectionTestUtils.setField(worker, "timeoutMillis", 45000L);
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
    }

    @Test
    @DisplayName("[Normal] sweep - completes cleanly when no pending or stuck jobs exist")
    void sweep_whenNoJobsPendingOrStuck_shouldDoNothing() {
        // Arrange
        when(jobRepository.findIdsByStatusUpdatedBefore(eq(ManagerExplanationWorker.JOB_PENDING), any()))
                .thenReturn(List.of());
        when(jobRepository.findIdsByStatusUpdatedBefore(eq(ManagerExplanationWorker.JOB_PROCESSING), any()))
                .thenReturn(List.of());

        // Act
        ReflectionTestUtils.invokeMethod(worker, "run", 20L);

        // Assert
        verifyNoInteractions(aiClient);
    }

    @Test
    @DisplayName("[Normal] sweep - invokes timeout handling when stuck PROCESSING job exists")
    void sweep_whenStuckProcessingJobExists_shouldCheckJob() {
        // Arrange
        when(jobRepository.findIdsByStatusUpdatedBefore(eq(ManagerExplanationWorker.JOB_PENDING), any()))
                .thenReturn(List.of());
        when(jobRepository.findIdsByStatusUpdatedBefore(eq(ManagerExplanationWorker.JOB_PROCESSING), any()))
                .thenReturn(List.of(10L));
        when(jobRepository.lockById(10L)).thenReturn(Optional.empty());

        // Act
        worker.sweep();

        // Assert
        verify(jobRepository, times(1)).lockById(10L);
        verifyNoInteractions(aiClient);
    }

    @Test
    @DisplayName("[Normal] sweep - processes pending job lot via AI and finalizes with notification")
    void sweep_whenPendingJobExists_shouldProcessLotAndFinalize() {
        User mgr = User.builder().userId(10L).fullName("Manager").build();
        Course course = Course.builder().courseId(1L).title("Java").build();
        Question q = Question.builder().questionId(50L).course(course).questionType("SINGLE_CHOICE")
                .content("What is JVM?").scoringVersion(1).build();
        AnswerOption opt = AnswerOption.builder().optionId(1L).question(q).optionText("Java Virtual Machine").isCorrect(true).build();
        ManagerExplanationJob job = ManagerExplanationJob.builder()
                .jobId(20L).user(mgr).status(ManagerExplanationWorker.JOB_PENDING)
                .totalCount(1).succeededCount(0).failedCount(0).build();
        ManagerExplanationJobItem item = ManagerExplanationJobItem.builder()
                .itemId(100L).job(job).question(q).status(ManagerExplanationWorker.ITEM_PENDING).build();

        when(jobRepository.findIdsByStatusUpdatedBefore(eq(ManagerExplanationWorker.JOB_PENDING), any()))
                .thenReturn(List.of(20L));
        when(jobRepository.findIdsByStatusUpdatedBefore(eq(ManagerExplanationWorker.JOB_PROCESSING), any()))
                .thenReturn(List.of());
        when(jobRepository.lockById(20L)).thenReturn(Optional.of(job));
        when(jobItemRepository.findByJob_JobIdOrderByItemIdAsc(20L))
                .thenReturn(List.of(item));
        when(jobItemRepository.findById(100L)).thenReturn(Optional.of(item));
        when(questionRepository.findActiveByIdsWithHierarchy(anyList())).thenReturn(List.of(q));
        when(questionRepository.findActiveById(50L)).thenReturn(Optional.of(q));
        when(answerOptionRepository.findByQuestionIds(anyCollection())).thenReturn(List.of(opt));
        when(aiClient.complete(any())).thenReturn(AiResponse.builder()
                .text("{\"items\":[{\"questionId\":50,\"explanation\":\"JVM executes Java bytecode.\"}]}")
                .inputTokens(40).outputTokens(30).build());
        when(questionRepository.findById(50L)).thenReturn(Optional.of(q));
        when(notificationRepository.save(any(Notification.class))).thenAnswer(inv -> inv.getArgument(0));

        ReflectionTestUtils.invokeMethod(worker, "run", 20L);

        assertEquals("JVM executes Java bytecode.", q.getAiExplanation());
        assertEquals(ManagerExplanationWorker.JOB_COMPLETED, job.getStatus());
        verify(userNotificationRepository).save(any());
    }

    @Test
    @DisplayName("[Normal] run - resolves CODE, ORDERING, and MATCHING answers in explanation batch")
    void run_whenCodeOrderingAndMatchingQuestions_shouldResolveAnswersAndSucceed() {
        User mgr = User.builder().userId(10L).fullName("Manager").build();
        Course course = Course.builder().courseId(1L).title("Java").build();
        Question qCode = Question.builder().questionId(51L).course(course).questionType("CODE")
                .content("Sum").scoringVersion(1).build();
        Question qOrder = Question.builder().questionId(52L).course(course).questionType("ORDERING")
                .content("Order").answerKey("{\"correctOrder\":[10,11]}").scoringVersion(1).build();
        Question qMatch = Question.builder().questionId(53L).course(course).questionType("MATCHING")
                .content("Match").answerKey("{\"pairs\":[{\"left\":\"A\",\"right\":\"1\"}]}").scoringVersion(1).build();
        AnswerOption o1 = AnswerOption.builder().optionId(10L).question(qOrder).optionText("Step 1").build();
        AnswerOption o2 = AnswerOption.builder().optionId(11L).question(qOrder).optionText("Step 2").build();

        ManagerExplanationJob job = ManagerExplanationJob.builder()
                .jobId(21L).user(mgr).status(ManagerExplanationWorker.JOB_PENDING)
                .totalCount(3).succeededCount(0).failedCount(0).build();
        ManagerExplanationJobItem i1 = ManagerExplanationJobItem.builder().itemId(101L).job(job).question(qCode).status(ManagerExplanationWorker.ITEM_PENDING).build();
        ManagerExplanationJobItem i2 = ManagerExplanationJobItem.builder().itemId(102L).job(job).question(qOrder).status(ManagerExplanationWorker.ITEM_PENDING).build();
        ManagerExplanationJobItem i3 = ManagerExplanationJobItem.builder().itemId(103L).job(job).question(qMatch).status(ManagerExplanationWorker.ITEM_PENDING).build();

        when(jobRepository.lockById(21L)).thenReturn(Optional.of(job));
        when(jobItemRepository.findByJob_JobIdOrderByItemIdAsc(21L)).thenReturn(List.of(i1, i2, i3));
        when(jobItemRepository.findById(101L)).thenReturn(Optional.of(i1));
        when(jobItemRepository.findById(102L)).thenReturn(Optional.of(i2));
        when(jobItemRepository.findById(103L)).thenReturn(Optional.of(i3));
        when(questionRepository.findActiveByIdsWithHierarchy(anyList())).thenReturn(List.of(qCode, qOrder, qMatch));
        when(questionRepository.findActiveById(51L)).thenReturn(Optional.of(qCode));
        when(questionRepository.findActiveById(52L)).thenReturn(Optional.of(qOrder));
        when(questionRepository.findActiveById(53L)).thenReturn(Optional.of(qMatch));
        when(answerOptionRepository.findByQuestionIds(anyCollection())).thenReturn(List.of(o1, o2));
        when(aiClient.complete(any())).thenReturn(AiResponse.builder()
                .text("{\"items\":[{\"questionId\":51,\"explanation\":\"Code exp\"},{\"questionId\":52,\"explanation\":\"Order exp\"},{\"questionId\":53,\"explanation\":\"Match exp\"}]}")
                .inputTokens(40).outputTokens(30).build());
        when(questionRepository.findById(51L)).thenReturn(Optional.of(qCode));
        when(questionRepository.findById(52L)).thenReturn(Optional.of(qOrder));
        when(questionRepository.findById(53L)).thenReturn(Optional.of(qMatch));
        when(notificationRepository.save(any(Notification.class))).thenAnswer(inv -> inv.getArgument(0));

        ReflectionTestUtils.invokeMethod(worker, "run", 21L);
        assertEquals(ManagerExplanationWorker.JOB_COMPLETED, job.getStatus());
        assertEquals(3, job.getSucceededCount());
    }
}
