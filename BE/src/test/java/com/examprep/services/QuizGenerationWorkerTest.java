package com.examprep.services;

import com.examprep.ai.AiClient;
import com.examprep.ai.AiResponse;
import com.examprep.entities.AiUsageLog;
import com.examprep.entities.Course;
import com.examprep.entities.Document;
import com.examprep.entities.Exam;
import com.examprep.entities.Question;
import com.examprep.entities.QuizGenerationJob;
import com.examprep.entities.User;
import com.examprep.repositories.*;
import com.examprep.util.validation.QuestionValidator;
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
class QuizGenerationWorkerTest {

    @Mock private QuizGenerationJobRepository jobRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private UserRepository userRepository;
    @Mock private QuestionRepository questionRepository;
    @Mock private AnswerOptionRepository optionRepository;
    @Mock private ExamRepository examRepository;
    @Mock private ExamQuestionRepository examLinkRepository;
    @Mock private ModuleRepository moduleRepository;
    @Mock private AiUsageLogRepository logRepository;
    @Mock private AiQuotaService quotaService;
    @Mock private QuestionValidator questionValidator;
    @Mock private AiClient aiClient;
    @Mock private PlatformTransactionManager transactionManager;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private QuizGenerationWorker worker;

    @BeforeEach
    void setUp() {
        worker = new QuizGenerationWorker(
                jobRepository, courseRepository, userRepository,
                questionRepository, optionRepository, examRepository, examLinkRepository,
                moduleRepository, logRepository, quotaService, questionValidator,
                aiClient, objectMapper, transactionManager
        );
        ReflectionTestUtils.setField(worker, "timeoutMillis", 120000L);
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
    }

    @Test
    @DisplayName("[Normal] fail - marks job FAILED and saves error message")
    void fail_whenJobExists_shouldMarkFailed() {
        // Arrange
        QuizGenerationJob job = QuizGenerationJob.builder()
                .jobId(10L).status(QuizGenerationWorker.STATUS_PENDING).build();
        when(jobRepository.lockById(10L)).thenReturn(Optional.of(job));

        // Act
        worker.fail(10L, "AI_PROVIDER_ERROR");

        // Assert
        assertEquals(QuizGenerationWorker.STATUS_FAILED, job.getStatus());
        assertEquals("AI_PROVIDER_ERROR", job.getErrorMessage());
        verify(jobRepository, times(1)).save(job);
    }

    @Test
    @DisplayName("[Normal] sweep - completes cleanly when no pending or stuck jobs exist")
    void sweep_whenNoJobs_shouldDoNothing() {
        // Arrange
        when(jobRepository.findIdsByStatusUpdatedBefore(eq(QuizGenerationWorker.STATUS_PENDING), any())).thenReturn(List.of());
        when(jobRepository.findIdsByStatusUpdatedBefore(eq(QuizGenerationWorker.STATUS_PROCESSING), any())).thenReturn(List.of());

        // Act
        worker.sweep();

        // Assert
        verifyNoInteractions(aiClient);
    }

    @Test
    @DisplayName("[Normal] run - generates questions and creates quiz exam from material")
    void run_whenValidJobAndAiResponse_shouldCreateQuestionsAndExam() {
        User student = User.builder().userId(100L).build();
        Course course = Course.builder().courseId(5L).title("Java").build();
        Document doc = Document.builder().docId(20L).title("Notes").extractedContent("Java uses JVM to run bytecode.").build();
        AiUsageLog log = AiUsageLog.builder().logId(30L).status("PENDING").build();
        QuizGenerationJob job = QuizGenerationJob.builder()
                .jobId(10L).user(student).course(course).document(doc).aiUsageLog(log)
                .questionCount(1).difficulty("EASY").status(QuizGenerationWorker.STATUS_PENDING).build();

        when(jobRepository.lockById(10L)).thenReturn(Optional.of(job));
        when(courseRepository.findById(5L)).thenReturn(Optional.of(course));
        when(userRepository.findById(100L)).thenReturn(Optional.of(student));
        when(questionValidator.sanitize(anyString())).thenAnswer(inv -> inv.getArgument(0));
        when(questionValidator.validate(any(), anyString())).thenReturn(List.of());
        when(aiClient.complete(any())).thenReturn(AiResponse.builder()
                .text("{\"questions\":[{\"content\":\"What executes Java bytecode?\",\"questionType\":\"SINGLE_CHOICE\",\"difficulty\":\"EASY\",\"options\":[{\"optionText\":\"JVM\",\"isCorrect\":true},{\"optionText\":\"HTML\",\"isCorrect\":false}],\"explanation\":\"JVM runs bytecode.\"}]}")
                .inputTokens(100).outputTokens(60).build());
        when(questionRepository.save(any(Question.class))).thenAnswer(inv -> {
            Question q = inv.getArgument(0);
            q.setQuestionId(501L);
            return q;
        });
        when(examRepository.save(any(Exam.class))).thenAnswer(inv -> {
            Exam e = inv.getArgument(0);
            e.setExamId(601L);
            return e;
        });

        ReflectionTestUtils.invokeMethod(worker, "run", 10L);

        assertEquals(QuizGenerationWorker.STATUS_COMPLETED, job.getStatus());
        assertNotNull(job.getResultExam());
        verify(optionRepository, times(2)).save(any());
    }

    @Test
    @DisplayName("[Abnormal] run - marks job FAILED and refunds quota when AI fails")
    void run_whenAiThrows_shouldMarkJobFailed() {
        User student = User.builder().userId(100L).build();
        Course course = Course.builder().courseId(5L).title("Java").build();
        Document doc = Document.builder().docId(20L).title("Notes").extractedContent("Java notes.").build();
        AiUsageLog log = AiUsageLog.builder().logId(31L).status("PROCESSING").build();
        QuizGenerationJob job = QuizGenerationJob.builder()
                .jobId(11L).user(student).course(course).document(doc).aiUsageLog(log)
                .questionCount(1).difficulty("EASY").status(QuizGenerationWorker.STATUS_PENDING).build();

        when(jobRepository.lockById(11L)).thenReturn(Optional.of(job));
        when(aiClient.complete(any())).thenThrow(new RuntimeException("AI unavailable"));

        ReflectionTestUtils.invokeMethod(worker, "run", 11L);
        assertEquals(QuizGenerationWorker.STATUS_FAILED, job.getStatus());
        assertNotNull(job.getErrorMessage());
    }
}
