package com.examprep.services.student;

import com.examprep.ai.AiClient;
import com.examprep.ai.AiResponse;
import com.examprep.dto.student.PersonalizationDtos;
import com.examprep.entities.AiPersonalizationJob;
import com.examprep.entities.AiRecommendationCache;
import com.examprep.entities.AiUsageLog;
import com.examprep.entities.AttemptAnswer;
import com.examprep.entities.Course;
import com.examprep.entities.Exam;
import com.examprep.entities.Question;
import com.examprep.entities.User;
import com.examprep.exceptions.BadRequestException;
import com.examprep.exceptions.ResourceNotFoundException;
import com.examprep.repositories.AiPersonalizationJobRepository;
import com.examprep.repositories.AiRecommendationCacheRepository;
import com.examprep.repositories.AiUsageLogRepository;
import com.examprep.repositories.CourseRepository;
import com.examprep.repositories.ExamRepository;
import com.examprep.repositories.LearningStatsRepository;
import com.examprep.repositories.StudentQuestionReviewRepository;
import com.examprep.repositories.UserRepository;
import com.examprep.services.AiQuotaService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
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

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PersonalizationServiceTest {

    @Mock private PracticeExamService practiceExamService;
    @Mock private LearningStats learningStats;
    @Mock private AiPersonalizationJobRepository jobRepository;
    @Mock private AiRecommendationCacheRepository cacheRepository;
    @Mock private LearningStatsRepository statsRepository;
    @Mock private AiUsageLogRepository logRepository;
    @Mock private ExamRepository examRepository;
    @Mock private UserRepository userRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private AiQuotaService quotaService;
    @Mock private AiClient aiClient;
    @Mock private PlatformTransactionManager transactionManager;
    @Mock private StudentQuestionReviewRepository reviewRepository;
    @Mock private QuestionReviewRecorder reviewRecorder;
    @Mock private StudyPlanner studyPlanner;

    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
    private PersonalizationService service;

    @BeforeEach
    void setUp() {
        service = new PersonalizationService(
                practiceExamService, learningStats, jobRepository, cacheRepository,
                statsRepository, logRepository, examRepository, userRepository,
                courseRepository, quotaService, aiClient, objectMapper,
                transactionManager, reviewRepository, reviewRecorder, studyPlanner
        );
        ReflectionTestUtils.setField(service, "smartTimeoutMillis", 60000L);
        ReflectionTestUtils.setField(service, "recommendationTimeoutMillis", 15000L);
        ReflectionTestUtils.setField(service, "weaknessTimeoutMillis", 15000L);
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        when(quotaService.snapshot(anyLong())).thenReturn(new AiQuotaService.Snapshot(
                10000, 100, 0, Instant.now().plusSeconds(3600), null, 0, null, null, 0, 0));
    }

    @Test
    @DisplayName("[Normal] smartStatus - returns COMPLETED status for sp-prefixed job")
    void smartStatus_whenCompletedJobExists_shouldReturnSmartStatus() {
        // Arrange
        AiPersonalizationJob job = AiPersonalizationJob.builder()
                .jobId(15L).studentId(100L).status("COMPLETED").resultExamId(99L)
                .analysisJson("{\"questionCount\":10,\"focusAreas\":[\"Loops\"],\"estimatedDifficulty\":\"MEDIUM\",\"selectionReason\":\"Focus on weak modules\",\"strategyBreakdown\":{\"weakPercent\":70,\"developingPercent\":20,\"strongPercent\":10}}")
                .build();
        when(jobRepository.findById(15L)).thenReturn(Optional.of(job));

        // Act
        PersonalizationDtos.SmartStatus status = service.smartStatus(100L, "sp-15");

        // Assert
        assertEquals("sp-15", status.jobId());
        assertEquals("COMPLETED", status.status());
        assertEquals(99L, status.examId());
        assertEquals(70, status.strategyBreakdown().weakPercent());
    }

    @Test
    @DisplayName("[Abnormal] smartStatus - throws ResourceNotFoundException on invalid id or missing job")
    void smartStatus_whenInvalidOrMissing_shouldThrow() {
        // Invalid id format
        assertThrows(ResourceNotFoundException.class, () -> service.smartStatus(100L, "bad-id"));

        // Missing job
        when(jobRepository.findById(99L)).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class, () -> service.smartStatus(100L, "sp-99"));
    }

    @Test
    @DisplayName("[Abnormal] recommendations - throws BadRequestException when courseId is invalid")
    void recommendations_whenInvalidCourseId_shouldThrowBadRequest() {
        // Act & Assert
        assertThrows(BadRequestException.class, () -> service.recommendations(100L, 0L));
        assertThrows(BadRequestException.class, () -> service.recommendations(100L, null));
    }

    private LearningStats.Stats sampleStats(int finishedAttempts, int wrongAnswers) {
        return new LearningStats.Stats(
                finishedAttempts,
                wrongAnswers,
                List.of(
                        new LearningStats.ModuleStat(10L, "OOP", 35, 10, 3, "DOWN"),
                        new LearningStats.ModuleStat(11L, "Collections", 85, 10, 8, "UP")
                ),
                List.of(new LearningStats.TypeStat("SINGLE_CHOICE", 60, 20, "STABLE")),
                List.of(new LearningStats.DifficultyStat("MEDIUM", 60, 20, "STABLE")),
                List.of(new LearningStats.Topic(12L, "Concurrency"))
        );
    }

    @Test
    @DisplayName("[Normal] recommendations - returns CACHED when fresh cache exists")
    void recommendations_whenCached_shouldReturnCachedSource() throws Exception {
        PersonalizationDtos.Recommendations cachedDto = new PersonalizationDtos.Recommendations(
                Instant.now(), "GENERATED", 1L, 70, List.of(), List.of(), List.of(), null, null);
        AiRecommendationCache cache = AiRecommendationCache.builder()
                .resultJson(objectMapper.writeValueAsString(cachedDto))
                .expiresAt(Instant.now().plusSeconds(600))
                .build();
        when(cacheRepository.findFirstByStudentIdAndCourseIdAndTypeAndPeriod(100L, 1L, "RECOMMENDATION", null))
                .thenReturn(Optional.of(cache));

        PersonalizationDtos.Recommendations res = service.recommendations(100L, 1L);
        assertEquals("CACHED", res.source());
        assertEquals(70, res.overallReadiness());
    }

    @Test
    @DisplayName("[Boundary] recommendations - returns early message when finishedAttempts < 3")
    void recommendations_whenLessThanThreeAttempts_shouldReturnEarlyMessage() {
        when(cacheRepository.findFirstByStudentIdAndCourseIdAndTypeAndPeriod(anyLong(), anyLong(), anyString(), any()))
                .thenReturn(Optional.empty());
        when(learningStats.forStudent(100L, 1L, LearningStats.ALL_TIME)).thenReturn(sampleStats(2, 4));
        when(practiceExamService.candidates(1L, List.of(), null)).thenReturn(List.of());
        when(statsRepository.courseDecks(eq(100L), eq(1L), any())).thenReturn(List.of());
        when(statsRepository.courseExams(eq(1L), any())).thenReturn(List.of());

        PersonalizationDtos.Recommendations res = service.recommendations(100L, 1L);
        assertEquals("GENERATED", res.source());
        assertTrue(res.recommendations().isEmpty());
        assertNotNull(res.message());
    }

    @Test
    @DisplayName("[Normal] recommendations - calls AI and returns validated recommendations")
    void recommendations_whenAiReturnsValidItems_shouldReturnGenerated() throws Exception {
        when(cacheRepository.findFirstByStudentIdAndCourseIdAndTypeAndPeriod(anyLong(), anyLong(), anyString(), any()))
                .thenReturn(Optional.empty());
        when(learningStats.forStudent(100L, 1L, LearningStats.ALL_TIME)).thenReturn(sampleStats(4, 6));
        when(practiceExamService.candidates(1L, List.of(), null)).thenReturn(List.of());
        when(statsRepository.answeredQuestions(100L, 1L)).thenReturn(5L);
        when(reviewRepository.countStaleWrong(eq(100L), eq(1L), any())).thenReturn(3L);
        when(statsRepository.courseDecks(eq(100L), eq(1L), any())).thenReturn(List.<Object[]>of(new Object[]{20L, "OOP Deck"}));
        when(statsRepository.courseExams(eq(1L), any())).thenReturn(List.<Object[]>of(new Object[]{30L, "Midterm", "OOP"}));
        when(statsRepository.bestScores(eq(100L), any())).thenReturn(List.<Object[]>of(new Object[]{30L, 55.0, 2}));
        when(userRepository.getReferenceById(100L)).thenReturn(User.builder().userId(100L).build());
        when(courseRepository.getReferenceById(1L)).thenReturn(Course.builder().courseId(1L).build());
        when(quotaService.allocate(any(), anyList())).thenReturn(List.of("FREE"));
        when(logRepository.save(any(AiUsageLog.class))).thenAnswer(inv -> {
            AiUsageLog log = inv.getArgument(0);
            log.setLogId(700L);
            return log;
        });
        when(logRepository.lockById(700L)).thenReturn(Optional.of(AiUsageLog.builder().logId(700L).status("PENDING").build()));

        String aiJson = """
                {"recommendations":[
                  {"type":"FLASHCARD_DECK","refId":20,"title":"X","reason":"Review OOP terms","priority":"HIGH"},
                  {"type":"EXAM","refId":30,"title":"Y","reason":"Retake midterm","priority":"MEDIUM"},
                  {"type":"REVIEW_SESSION","refId":999,"title":"Mistakes","reason":"Review stale wrong","priority":"LOW"},
                  {"type":"WEAK_TOPIC","refId":10,"title":"Z","reason":"Weak OOP accuracy","priority":"HIGH"}
                ]}
                """;
        when(aiClient.complete(any())).thenReturn(AiResponse.builder().text(aiJson).inputTokens(100).outputTokens(80).build());

        PersonalizationDtos.Recommendations res = service.recommendations(100L, 1L);
        assertEquals("GENERATED", res.source());
        assertEquals(3, res.recommendations().size());
        verify(cacheRepository).save(any(AiRecommendationCache.class));
    }

    @Test
    @DisplayName("[Normal] weaknessReport - returns CACHED and GENERATED report with wrongSample & actionPlan")
    void weaknessReport_whenCachedOrGenerated_shouldReturnReport() throws Exception {
        // Cached hit
        PersonalizationDtos.WeaknessReport cached = new PersonalizationDtos.WeaknessReport(
                Instant.now(), "GENERATED", 1L, "LAST_7_DAYS", "Summary", List.of(), List.of(), List.of(), List.of(), List.of(), null, false);
        AiRecommendationCache cache = AiRecommendationCache.builder()
                .resultJson(objectMapper.writeValueAsString(cached))
                .expiresAt(Instant.now().plusSeconds(600))
                .build();
        when(cacheRepository.findFirstByStudentIdAndCourseIdAndTypeAndPeriod(100L, 1L, "WEAKNESS_REPORT", "LAST_7_DAYS"))
                .thenReturn(Optional.of(cache));
        assertEquals("CACHED", service.weaknessReport(100L, new PersonalizationDtos.WeaknessRequest(1L, "LAST_7_DAYS")).source());

        // Generated path
        when(cacheRepository.findFirstByStudentIdAndCourseIdAndTypeAndPeriod(100L, 1L, "WEAKNESS_REPORT", "ALL_TIME"))
                .thenReturn(Optional.empty());
        when(learningStats.forStudent(eq(100L), eq(1L), any())).thenReturn(sampleStats(5, 6));
        com.examprep.entities.Module oopMod = com.examprep.entities.Module.builder().moduleId(10L).title("OOP").build();
        Question q = Question.builder().questionId(50L).module(oopMod).questionType("SINGLE_CHOICE")
                .difficulty("MEDIUM").content("What is polymorphism?").aiExplanation("Exp").build();
        AttemptAnswer wrongAns = AttemptAnswer.builder().question(q).displaySnapshot("{\"content\":\"What is polymorphism?\"}")
                .response("{}").keySnapshot("{}").aiFeedbackJson("{\"overallFeedback\":\"Check overriding\"}").build();
        when(statsRepository.wrongAnswers(eq(100L), eq(1L), any(), any())).thenReturn(List.of(wrongAns));
        when(reviewRecorder.optionTexts(anyList())).thenReturn(java.util.Map.of());
        when(reviewRecorder.describe(any(), any(), any())).thenReturn("Option B");
        when(reviewRecorder.describeKey(any(), any())).thenReturn("Option A");
        when(statsRepository.courseDecks(eq(100L), eq(1L), any())).thenReturn(List.<Object[]>of(new Object[]{20L, "OOP Deck"}));
        when(statsRepository.courseExams(eq(1L), any())).thenReturn(List.<Object[]>of(new Object[]{30L, "Midterm", "OOP"}));
        when(statsRepository.bestScores(eq(100L), any())).thenReturn(List.of());
        when(userRepository.getReferenceById(100L)).thenReturn(User.builder().userId(100L).build());
        when(courseRepository.getReferenceById(1L)).thenReturn(Course.builder().courseId(1L).build());
        when(quotaService.allocate(any(), anyList())).thenReturn(List.of("FREE"));
        when(logRepository.save(any(AiUsageLog.class))).thenAnswer(inv -> {
            AiUsageLog log = inv.getArgument(0);
            log.setLogId(701L);
            return log;
        });
        when(logRepository.lockById(701L)).thenReturn(Optional.of(AiUsageLog.builder().logId(701L).status("PENDING").build()));

        String aiWeakJson = """
                {
                  "summary": "Overall accuracy is 60% with weak OOP.",
                  "categories": [{"categoryId": 10, "commonMistakes": [{"pattern": "Confuses overload and override", "questionIds": [50], "frequency": 2, "suggestion": "Review OOP", "refType": "DECK", "refId": 20}]}],
                  "actionPlan": [{"stepTitle": "Study OOP", "description": "Study deck", "actionType": "STUDY_DECK", "targetId": 20, "buttonLabel": "Study"}]
                }
                """;
        when(aiClient.complete(any())).thenReturn(AiResponse.builder().text(aiWeakJson).inputTokens(120).outputTokens(90).build());

        PersonalizationDtos.WeaknessReport gen = service.weaknessReport(100L, new PersonalizationDtos.WeaknessRequest(1L, "ALL_TIME"));
        assertEquals("GENERATED", gen.source());
        assertEquals(1, gen.actionPlan().size());
        assertEquals("STUDY_DECK", gen.actionPlan().get(0).actionType());
    }

    @Test
    @DisplayName("[Normal] runSmartPractice & sweepExpiredJobs - handles missing work and expires stale jobs")
    void runSmartPracticeAndSweep_whenMissingOrExpired_shouldFailJobsGracefully() {
        // Missing work -> failJob
        AiPersonalizationJob procJob = AiPersonalizationJob.builder()
                .jobId(88L).studentId(100L).status("PROCESSING").analysisJson("{\"logId\":55}").build();
        when(jobRepository.lockById(88L)).thenReturn(Optional.of(procJob));
        when(logRepository.lockById(55L)).thenReturn(Optional.of(AiUsageLog.builder().logId(55L).status("PROCESSING").build()));

        service.runSmartPractice(88L);
        assertEquals("FAILED", procJob.getStatus());
        assertEquals("LOST", procJob.getErrorMessage());

        // sweepExpiredJobs
        AiPersonalizationJob expired = AiPersonalizationJob.builder()
                .jobId(89L).studentId(100L).status("PROCESSING").analysisJson("{\"logId\":56}").build();
        when(jobRepository.findByStatusAndExpiresAtBefore(eq("PROCESSING"), any())).thenReturn(List.of(expired));
        when(jobRepository.lockById(89L)).thenReturn(Optional.of(expired));
        when(logRepository.lockById(56L)).thenReturn(Optional.of(AiUsageLog.builder().logId(56L).status("PROCESSING").build()));

        service.sweepExpiredJobs();
        assertEquals("FAILED", expired.getStatus());
        assertEquals("EXPIRED", expired.getErrorMessage());
    }

    @Test
    @DisplayName("[Normal] startSmartPractice & runSmartPractice - generates smart exam and completes job")
    void startAndRunSmartPractice_whenValid_shouldGenerateExamAndCompleteJob() throws Exception {
        when(learningStats.forStudent(100L, 1L, LearningStats.ALL_TIME)).thenReturn(sampleStats(3, 5));
        when(courseRepository.findById(1L)).thenReturn(Optional.of(Course.builder().courseId(1L).title("Java Core").build()));
        List<com.examprep.dto.student.QuestionCandidate> pool = List.of(
                new com.examprep.dto.student.QuestionCandidate(1L, 10L, "OOP", "EASY", "SINGLE_CHOICE", "Q1"),
                new com.examprep.dto.student.QuestionCandidate(2L, 10L, "OOP", "MEDIUM", "SINGLE_CHOICE", "Q2")
        );
        when(practiceExamService.candidatesForExamType(1L, "QUIZ", List.of(), null)).thenReturn(pool);
        when(userRepository.getReferenceById(100L)).thenReturn(User.builder().userId(100L).build());
        when(courseRepository.getReferenceById(1L)).thenReturn(Course.builder().courseId(1L).build());
        when(quotaService.allocate(any(), anyList())).thenReturn(List.of("FREE"));
        when(logRepository.save(any(AiUsageLog.class))).thenAnswer(inv -> {
            AiUsageLog l = inv.getArgument(0);
            l.setLogId(710L);
            return l;
        });
        when(logRepository.findById(710L)).thenReturn(Optional.of(AiUsageLog.builder().logId(710L).status("PENDING").build()));

        AiPersonalizationJob savedJob = AiPersonalizationJob.builder()
                .jobId(90L).studentId(100L).courseId(1L).status("PROCESSING").analysisJson("{\"logId\":710}").build();
        when(jobRepository.save(any(AiPersonalizationJob.class))).thenReturn(savedJob);

        PersonalizationDtos.SmartStarted started;
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            started = service.startSmartPractice(100L,
                    new PersonalizationDtos.SmartRequest(1L, 2, 20, "Focus on OOP", "Smart OOP", "QUIZ"));
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
        assertEquals("sp-90", started.jobId());
        assertTrue(started.earlyAnalysis());

        // Now run background worker step directly
        when(aiClient.complete(any())).thenReturn(AiResponse.builder()
                .text("{\"questionIds\":[1,2],\"selectionReason\":\"Targets weak OOP module\"}")
                .inputTokens(100).outputTokens(50).build());
        when(jobRepository.lockById(90L)).thenReturn(Optional.of(savedJob));
        when(practiceExamService.createGeneratedExam(eq(100L), eq(1L), eq("Smart OOP"), eq("SMART_PRACTICE"), eq(20), anyList(), isNull()))
                .thenReturn(Exam.builder().examId(500L).build());
        when(logRepository.lockById(710L)).thenReturn(Optional.of(AiUsageLog.builder().logId(710L).status("PROCESSING").build()));

        service.runSmartPractice(90L);
        assertEquals("COMPLETED", savedJob.getStatus());
        assertEquals(500L, savedJob.getResultExamId());
    }

    @Test
    @DisplayName("[Abnormal] runSmartPractice - refunds quota and marks FAILED when AI throws error")
    void runSmartPractice_whenAiFails_shouldMarkFailedAndRefund() {
        when(learningStats.forStudent(100L, 1L, LearningStats.ALL_TIME)).thenReturn(sampleStats(3, 5));
        when(courseRepository.findById(1L)).thenReturn(Optional.of(Course.builder().courseId(1L).title("Java").build()));
        List<com.examprep.dto.student.QuestionCandidate> pool = List.of(
                new com.examprep.dto.student.QuestionCandidate(1L, 10L, "OOP", "EASY", "SINGLE_CHOICE", "Q1")
        );
        when(practiceExamService.candidatesForExamType(1L, "QUIZ", List.of(), null)).thenReturn(pool);
        when(userRepository.getReferenceById(100L)).thenReturn(User.builder().userId(100L).build());
        when(courseRepository.getReferenceById(1L)).thenReturn(Course.builder().courseId(1L).build());
        when(quotaService.allocate(any(), anyList())).thenReturn(List.of("FREE"));
        when(logRepository.save(any(AiUsageLog.class))).thenAnswer(inv -> {
            AiUsageLog l = inv.getArgument(0);
            l.setLogId(711L);
            return l;
        });
        when(logRepository.findById(711L)).thenReturn(Optional.of(AiUsageLog.builder().logId(711L).status("PENDING").build()));
        AiPersonalizationJob savedJob = AiPersonalizationJob.builder()
                .jobId(91L).studentId(100L).courseId(1L).status("PROCESSING").analysisJson("{\"logId\":711}").build();
        when(jobRepository.save(any(AiPersonalizationJob.class))).thenReturn(savedJob);

        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            service.startSmartPractice(100L, new PersonalizationDtos.SmartRequest(1L, 1, 15, null, null, "QUIZ"));
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }

        when(aiClient.complete(any())).thenThrow(new RuntimeException("AI timeout"));
        when(jobRepository.lockById(91L)).thenReturn(Optional.of(savedJob));
        when(logRepository.lockById(711L)).thenReturn(Optional.of(AiUsageLog.builder().logId(711L).status("PROCESSING").build()));

        service.runSmartPractice(91L);
        assertEquals("FAILED", savedJob.getStatus());
        assertEquals("AI_UPSTREAM_ERROR", savedJob.getErrorMessage());
    }
}
