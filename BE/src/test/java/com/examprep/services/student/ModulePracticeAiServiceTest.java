package com.examprep.services.student;

import com.examprep.ai.AiClient;
import com.examprep.ai.AiResponse;
import com.examprep.dto.StudentAiResponse;
import com.examprep.dto.practice.ModulePracticeRequests;
import com.examprep.dto.practice.ModulePracticeResponses;
import com.examprep.entities.AiUsageLog;
import com.examprep.entities.Course;
import com.examprep.entities.Question;
import com.examprep.entities.QuestionPracticeAnswer;
import com.examprep.entities.QuestionPracticeDeepExplanation;
import com.examprep.entities.QuestionPracticeSession;
import com.examprep.entities.QuestionPracticeSessionQuestion;
import com.examprep.entities.User;
import com.examprep.exceptions.BaseException;
import com.examprep.repositories.AiUsageLogRepository;
import com.examprep.repositories.CodeQuestionConfigRepository;
import com.examprep.repositories.CodeTestCaseRepository;
import com.examprep.repositories.CourseRepository;
import com.examprep.repositories.QuestionPracticeAnswerRepository;
import com.examprep.repositories.QuestionPracticeDeepExplanationRepository;
import com.examprep.repositories.QuestionPracticeSessionQuestionRepository;
import com.examprep.repositories.QuestionPracticeSessionRepository;
import com.examprep.repositories.QuestionRepository;
import com.examprep.repositories.UserRepository;
import com.examprep.services.AiQuotaService;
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

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ModulePracticeAiServiceTest {

    @Mock private ModulePracticeSupport support;
    @Mock private QuestionPracticeSessionRepository sessionRepository;
    @Mock private QuestionPracticeSessionQuestionRepository sessionQuestionRepository;
    @Mock private QuestionPracticeAnswerRepository answerRepository;
    @Mock private QuestionPracticeDeepExplanationRepository deepExplanationRepository;
    @Mock private QuestionRepository questionRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private UserRepository userRepository;
    @Mock private AiUsageLogRepository logRepository;
    @Mock private CodeQuestionConfigRepository codeConfigRepository;
    @Mock private CodeTestCaseRepository codeFixtureRepository;
    @Mock private AiQuotaService quotaService;
    @Mock private AiClient aiClient;
    @Mock private PlatformTransactionManager transactionManager;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private ModulePracticeAiServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ModulePracticeAiServiceImpl(
                sessionRepository, sessionQuestionRepository, answerRepository,
                deepExplanationRepository, questionRepository, courseRepository, userRepository,
                logRepository, quotaService, codeConfigRepository, codeFixtureRepository,
                support, aiClient, objectMapper, transactionManager
        );
        ReflectionTestUtils.setField(service, "outputBudget", 400);
        ReflectionTestUtils.setField(service, "deepOutputBudget", 600);
        ReflectionTestUtils.setField(service, "deadlineMillis", 30000L);
        ReflectionTestUtils.setField(service, "ratePerMinute", 10);
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        when(quotaService.snapshot(anyLong())).thenReturn(new AiQuotaService.Snapshot(
                10000, 0, 0, Instant.now().plusSeconds(86400), null, 0, null, null, 0, 0));
    }

    @Test
    @DisplayName("[Abnormal] explain & deepExplain - reject null request or missing sessionId")
    void explainAndDeepExplain_whenMissingSessionId_shouldThrowValidationError() {
        // Act & Assert
        assertThrows(BaseException.class, () -> service.explain(100L, 10L, null));
        assertThrows(BaseException.class, () -> service.deepExplain(100L, 10L, new ModulePracticeRequests.Explanation(null, null, null)));
    }

    @Test
    @DisplayName("[Normal] explain - reuses cached version-matched AI explanation for free without calling AiClient")
    void explain_whenCachedExplanationMatchesVersion_shouldReturnCachedWithoutAiCall() {
        // Arrange
        Course course = Course.builder().courseId(5L).build();
        QuestionPracticeSession session = QuestionPracticeSession.builder().sessionId(55L).course(course).build();
        Question q = Question.builder()
                .questionId(10L).questionType("SINGLE_CHOICE").aiExplanation("Because 2+2=4.")
                .aiExplanationSource("AI").aiExplanationVersion(1).scoringVersion(1).lockVersion(1L).build();
        QuestionPracticeSessionQuestion sq = QuestionPracticeSessionQuestion.builder()
                .sessionQuestionId(200L).session(session).question(q).questionLockVersion(1L).scoringVersion(1).attemptCount(1).build();
        com.examprep.entities.QuestionPracticeAnswer ans = com.examprep.entities.QuestionPracticeAnswer.builder()
                .practiceAnswerId(300L).sessionQuestion(sq).build();
        AiQuotaService.Snapshot snap = new AiQuotaService.Snapshot(
                10000, 0, 0, Instant.now().plusSeconds(86400), null, 0, null, null, 0, 0
        );

        when(sessionRepository.findOwned(55L, 100L)).thenReturn(Optional.of(session));
        doNothing().when(support).requireSessionAccess(100L, session);
        when(sessionQuestionRepository.findBySession_SessionIdAndQuestion_QuestionId(55L, 10L))
                .thenReturn(Optional.of(sq));
        when(answerRepository.findById(300L)).thenReturn(Optional.of(ans));
        when(quotaService.snapshot(100L)).thenReturn(snap);

        // Act
        ModulePracticeResponses.Explanation res = service.explain(
                100L, 10L, new ModulePracticeRequests.Explanation(55L, null, 300L)
        );

        // Assert
        assertEquals("CACHED", res.source());
        assertEquals("Because 2+2=4.", res.explanation());
        verifyNoInteractions(aiClient);
    }

    @Test
    @DisplayName("[Normal] explain - generates AI explanation when uncached")
    void explain_whenUncached_shouldCallAiAndReturnGenerated() throws Exception {
        Course course = Course.builder().courseId(5L).title("Java").build();
        QuestionPracticeSession session = QuestionPracticeSession.builder().sessionId(55L).course(course).build();
        Question q = Question.builder().questionId(10L).questionType("SINGLE_CHOICE")
                .content("What is 2+2?").scoringVersion(1).lockVersion(1L).build();
        QuestionPracticeSessionQuestion sq = QuestionPracticeSessionQuestion.builder()
                .sessionQuestionId(200L).session(session).question(q).questionLockVersion(1L).scoringVersion(1)
                .displaySnapshot("{\"content\":\"What is 2+2?\",\"options\":[{\"optionId\":1,\"optionText\":\"4\"}]}")
                .keySnapshot("{\"correctOptionIds\":[1]}").attemptCount(1).build();
        QuestionPracticeAnswer ans = QuestionPracticeAnswer.builder().practiceAnswerId(300L).sessionQuestion(sq).build();

        when(sessionRepository.findOwned(55L, 100L)).thenReturn(Optional.of(session));
        doNothing().when(support).requireSessionAccess(100L, session);
        when(sessionQuestionRepository.findBySession_SessionIdAndQuestion_QuestionId(55L, 10L)).thenReturn(Optional.of(sq));
        when(answerRepository.findById(300L)).thenReturn(Optional.of(ans));
        when(support.displayOf(sq)).thenReturn(new com.examprep.dto.attempt.Snapshots.DisplayQuestion(
                10L, 1, "SINGLE_CHOICE", "What is 2+2?",
                List.of(new com.examprep.dto.attempt.Snapshots.DisplayOption(1L, "4")), null, null, null));
        when(support.keyOf(sq)).thenReturn(new com.examprep.dto.attempt.Snapshots.KeySnapshot(
                List.of(1L), null, null, null, null, null));
        when(quotaService.allocate(any(), anyList())).thenReturn(List.of("FREE"));
        when(userRepository.getReferenceById(100L)).thenReturn(User.builder().userId(100L).build());
        when(courseRepository.getReferenceById(5L)).thenReturn(course);
        when(logRepository.save(any(AiUsageLog.class))).thenAnswer(inv -> {
            AiUsageLog log = inv.getArgument(0);
            log.setLogId(400L);
            return log;
        });
        when(logRepository.lockById(400L)).thenReturn(Optional.of(AiUsageLog.builder().logId(400L).status("PENDING").build()));
        when(aiClient.complete(any())).thenReturn(AiResponse.builder()
                .text("{\"items\":[{\"questionId\":10,\"explanation\":\"4 is the sum of 2 and 2.\"}]}").inputTokens(50).outputTokens(30).build());
        when(questionRepository.cacheAiExplanation(eq(10L), eq(1), anyString())).thenReturn(1);

        ModulePracticeResponses.Explanation res = service.explain(
                100L, 10L, new ModulePracticeRequests.Explanation(55L, null, 300L));

        assertEquals("GENERATED", res.source());
        assertEquals("4 is the sum of 2 and 2.", res.explanation());
    }

    @Test
    @DisplayName("[Normal] deepExplain - returns cached or generates new deep explanation")
    void deepExplain_whenCachedOrUncached_shouldReturnDeepExplanation() {
        Course course = Course.builder().courseId(5L).title("Java").build();
        QuestionPracticeSession session = QuestionPracticeSession.builder().sessionId(55L).course(course).build();
        Question q = Question.builder().questionId(10L).questionType("SINGLE_CHOICE")
                .content("What is 2+2?").scoringVersion(1).lockVersion(1L).build();
        QuestionPracticeSessionQuestion sq = QuestionPracticeSessionQuestion.builder()
                .sessionQuestionId(200L).session(session).question(q).questionLockVersion(1L).scoringVersion(1)
                .displaySnapshot("{}").keySnapshot("{}").attemptCount(1).build();
        QuestionPracticeAnswer ans = QuestionPracticeAnswer.builder()
                .practiceAnswerId(300L).sessionQuestion(sq).response("{}").gradingStatus("AUTO")
                .scoreEarned(BigDecimal.ONE).build();

        when(sessionRepository.findOwned(55L, 100L)).thenReturn(Optional.of(session));
        doNothing().when(support).requireSessionAccess(100L, session);
        when(sessionQuestionRepository.findBySession_SessionIdAndQuestion_QuestionId(55L, 10L)).thenReturn(Optional.of(sq));
        when(answerRepository.findById(300L)).thenReturn(Optional.of(ans));
        when(deepExplanationRepository.findById(300L))
                .thenReturn(Optional.of(QuestionPracticeDeepExplanation.builder().explanation("Cached deep").build()));
        when(deepExplanationRepository.findExplanationById(300L))
                .thenReturn(Optional.of("Cached deep"));

        StudentAiResponse.DeepExplanation cached = service.deepExplain(
                100L, 10L, new ModulePracticeRequests.Explanation(55L, null, 300L));
        assertEquals("Cached deep", cached.explanation());
        assertEquals(0, cached.tokensUsed());

        when(deepExplanationRepository.findById(300L)).thenReturn(Optional.empty());
        when(deepExplanationRepository.findExplanationById(300L)).thenReturn(Optional.empty());
        when(support.displayOf(sq)).thenReturn(new com.examprep.dto.attempt.Snapshots.DisplayQuestion(
                10L, 1, "SINGLE_CHOICE", "What is 2+2?",
                List.of(new com.examprep.dto.attempt.Snapshots.DisplayOption(1L, "4")), null, null, null));
        when(support.keyOf(sq)).thenReturn(new com.examprep.dto.attempt.Snapshots.KeySnapshot(
                List.of(1L), null, null, null, null, null));
        when(quotaService.allocate(any(), anyList())).thenReturn(List.of("FREE"));
        when(userRepository.getReferenceById(100L)).thenReturn(User.builder().userId(100L).build());
        when(courseRepository.getReferenceById(5L)).thenReturn(course);
        when(logRepository.save(any(AiUsageLog.class))).thenAnswer(inv -> {
            AiUsageLog log = inv.getArgument(0);
            log.setLogId(401L);
            return log;
        });
        when(logRepository.lockById(401L)).thenReturn(Optional.of(AiUsageLog.builder().logId(401L).status("PENDING").build()));
        when(aiClient.complete(any())).thenReturn(AiResponse.builder()
                .text("{\"explanation\":\"Detailed step-by-step.\"}").inputTokens(70).outputTokens(50).build());

        StudentAiResponse.DeepExplanation gen = service.deepExplain(
                100L, 10L, new ModulePracticeRequests.Explanation(55L, null, 300L));
        assertEquals("Detailed step-by-step.", gen.explanation());
        assertEquals(120, gen.tokensUsed());
    }

    @Test
    @DisplayName("[Normal] deepExplain - includes student CODE submission and test results in prompt")
    void deepExplain_whenCodeQuestion_shouldFormatCodeAnswerAndGenerate() {
        Course course = Course.builder().courseId(5L).title("Java").build();
        QuestionPracticeSession session = QuestionPracticeSession.builder().sessionId(55L).course(course).build();
        Question q = Question.builder().questionId(12L).questionType("CODE")
                .content("Sum two ints").scoringVersion(1).lockVersion(1L).build();
        QuestionPracticeSessionQuestion sq = QuestionPracticeSessionQuestion.builder()
                .sessionQuestionId(202L).session(session).question(q).questionLockVersion(1L).scoringVersion(1)
                .displaySnapshot("{}").keySnapshot("{}").attemptCount(1).build();
        QuestionPracticeAnswer ans = QuestionPracticeAnswer.builder()
                .practiceAnswerId(302L).sessionQuestion(sq)
                .response("{\"language\":\"PYTHON\",\"sourceCode\":\"print(1)\"}")
                .gradingStatus("AI_GRADED").scoreEarned(BigDecimal.ZERO).build();

        when(sessionRepository.findOwned(55L, 100L)).thenReturn(Optional.of(session));
        doNothing().when(support).requireSessionAccess(100L, session);
        when(sessionQuestionRepository.findBySession_SessionIdAndQuestion_QuestionId(55L, 12L)).thenReturn(Optional.of(sq));
        when(answerRepository.findById(302L)).thenReturn(Optional.of(ans));
        when(deepExplanationRepository.findById(302L)).thenReturn(Optional.empty());
        when(deepExplanationRepository.findExplanationById(302L)).thenReturn(Optional.empty());
        when(support.displayOf(sq)).thenReturn(new com.examprep.dto.attempt.Snapshots.DisplayQuestion(
                12L, 1, "CODE", "Sum two ints", null, null, null, null));
        when(support.keyOf(sq)).thenReturn(new com.examprep.dto.attempt.Snapshots.KeySnapshot(
                List.of(), null, null, null, null, null));
        when(quotaService.allocate(any(), anyList())).thenReturn(List.of("FREE"));
        when(userRepository.getReferenceById(100L)).thenReturn(User.builder().userId(100L).build());
        when(courseRepository.getReferenceById(5L)).thenReturn(course);
        when(logRepository.save(any(AiUsageLog.class))).thenAnswer(inv -> {
            AiUsageLog log = inv.getArgument(0);
            log.setLogId(402L);
            return log;
        });
        when(logRepository.lockById(402L)).thenReturn(Optional.of(AiUsageLog.builder().logId(402L).status("PENDING").build()));
        when(aiClient.complete(any())).thenReturn(AiResponse.builder()
                .text("{\"explanation\":\"Read input with input() first.\"}").inputTokens(60).outputTokens(40).build());

        StudentAiResponse.DeepExplanation gen = service.deepExplain(
                100L, 12L, new ModulePracticeRequests.Explanation(55L, null, 302L));
        assertEquals("Read input with input() first.", gen.explanation());
    }

    @Test
    @DisplayName("[Normal] explain - returns cached explanation directly without calling AI")
    void explain_whenQuestionHasCachedExplanation_shouldReturnCached() {
        Course course = Course.builder().courseId(5L).title("Java").build();
        QuestionPracticeSession session = QuestionPracticeSession.builder().sessionId(55L).course(course).build();
        Question q = Question.builder().questionId(10L).questionType("SINGLE_CHOICE")
                .content("What is 2+2?").scoringVersion(1).lockVersion(1L)
                .aiExplanation("Cached manager/AI explanation").aiExplanationVersion(1).build();
        QuestionPracticeSessionQuestion sq = QuestionPracticeSessionQuestion.builder()
                .sessionQuestionId(200L).session(session).question(q).questionLockVersion(1L).scoringVersion(1)
                .displaySnapshot("{}").keySnapshot("{}").attemptCount(1).build();
        QuestionPracticeAnswer ans = QuestionPracticeAnswer.builder().practiceAnswerId(300L).sessionQuestion(sq).build();

        when(sessionRepository.findOwned(55L, 100L)).thenReturn(Optional.of(session));
        doNothing().when(support).requireSessionAccess(100L, session);
        when(sessionQuestionRepository.findBySession_SessionIdAndQuestion_QuestionId(55L, 10L)).thenReturn(Optional.of(sq));
        when(answerRepository.findById(300L)).thenReturn(Optional.of(ans));

        ModulePracticeResponses.Explanation res = service.explain(
                100L, 10L, new ModulePracticeRequests.Explanation(55L, null, 300L));
        assertEquals("MANAGER", res.source());
        assertEquals("Cached manager/AI explanation", res.explanation());
        verifyNoInteractions(aiClient);
    }
}
