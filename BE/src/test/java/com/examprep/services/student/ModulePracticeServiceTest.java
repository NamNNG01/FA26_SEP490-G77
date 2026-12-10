package com.examprep.services.student;

import com.examprep.dto.practice.ModulePracticeRequests;
import com.examprep.dto.practice.ModulePracticeResponses;
import com.examprep.entities.Course;
import com.examprep.entities.Module;
import com.examprep.entities.Question;
import com.examprep.entities.QuestionPracticeSession;
import com.examprep.entities.QuestionPracticeSessionQuestion;
import com.examprep.entities.User;
import com.examprep.exceptions.BaseException;
import com.examprep.repositories.CodeQuestionConfigRepository;
import com.examprep.repositories.CodeTestCaseRepository;
import com.examprep.repositories.QuestionMediaRepository;
import com.examprep.repositories.QuestionPracticeAnswerRepository;
import com.examprep.repositories.QuestionPracticeProgressRepository;
import com.examprep.repositories.QuestionPracticeSessionQuestionRepository;
import com.examprep.repositories.QuestionPracticeSessionRepository;
import com.examprep.repositories.QuestionRepository;
import com.examprep.repositories.StudentQuestionReviewRepository;
import com.examprep.repositories.UserRepository;
import com.examprep.services.AttemptPaperFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ModulePracticeServiceTest {

    @Mock private ModulePracticeSupport support;
    @Mock private QuestionPracticeSessionRepository sessionRepository;
    @Mock private QuestionPracticeSessionQuestionRepository sessionQuestionRepository;
    @Mock private QuestionPracticeAnswerRepository answerRepository;
    @Mock private QuestionPracticeProgressRepository progressRepository;
    @Mock private QuestionRepository questionRepository;
    @Mock private QuestionMediaRepository mediaRepository;
    @Mock private StudentQuestionReviewRepository reviewRepository;
    @Mock private UserRepository userRepository;
    @Mock private AttemptPaperFactory paperFactory;
    @Mock private PlatformTransactionManager transactionManager;
    @Mock private CodeQuestionConfigRepository codeConfigRepository;
    @Mock private CodeTestCaseRepository codeFixtureRepository;

    private ModulePracticeServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ModulePracticeServiceImpl(
                support, sessionRepository, sessionQuestionRepository,
                answerRepository, progressRepository, questionRepository,
                mediaRepository, reviewRepository, userRepository,
                paperFactory, transactionManager, codeConfigRepository, codeFixtureRepository
        );
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
    }

    @Test
    @DisplayName("[Normal] overview - computes module practice progress and accuracyRate")
    void overview_whenModuleHasProgress_shouldReturnAggregatedOverview() {
        // Arrange
        Course course = Course.builder().courseId(5L).title("CS").build();
        Module module = Module.builder().moduleId(10L).title("OOP").course(course).build();
        PracticeScope scope = PracticeScope.ofModule(module);

        when(support.requireModuleScope(100L, 10L)).thenReturn(scope);
        when(questionRepository.countPracticeDrawable(10L)).thenReturn(20L);
        when(progressRepository.summarizeModule(100L, 10L))
                .thenReturn(Collections.singletonList(new Object[]{8L, 10L, 10L, 7L, 3L, 6L, 2L}));
        when(sessionRepository.findFirstByUser_UserIdAndModule_ModuleIdAndStatusOrderBySessionIdDesc(
                100L, 10L, QuestionPracticeSession.STATUS_IN_PROGRESS)).thenReturn(Optional.empty());

        // Act
        ModulePracticeResponses.Overview overview = service.overview(100L, 10L);

        // Assert
        assertEquals(20L, overview.totalQuestions());
        assertEquals(8L, overview.practicedQuestions());
        assertEquals(new BigDecimal("0.7000"), overview.accuracyRate());
        assertNull(overview.activeSession());
    }

    @Test
    @DisplayName("[Normal] startOrResume - resumes open session when one already exists")
    void startOrResume_whenOpenSessionExists_shouldResumeExistingSession() {
        // Arrange
        Course course = Course.builder().courseId(5L).title("CS").build();
        Module module = Module.builder().moduleId(10L).title("OOP").course(course).build();
        PracticeScope scope = PracticeScope.ofModule(module);
        QuestionPracticeSession existing = QuestionPracticeSession.builder().sessionId(55L).status("IN_PROGRESS").build();
        ModulePracticeResponses.SessionDetail detail = new ModulePracticeResponses.SessionDetail(
                55L, 10L, "OOP", 5L, "CS", "ALL", 5, 2, 1, "IN_PROGRESS",
                null, null, null, 0, true, null, null, List.of()
        );
        when(support.requireModuleScope(100L, 10L)).thenReturn(scope);
        when(sessionRepository.findFirstByUser_UserIdAndModule_ModuleIdAndStatusOrderBySessionIdDesc(
                100L, 10L, QuestionPracticeSession.STATUS_IN_PROGRESS)).thenReturn(Optional.of(existing));
        when(support.detailOf(existing, true)).thenReturn(detail);

        // Act
        ModulePracticeResponses.SessionDetail res = service.startOrResume(100L, 10L, null);

        // Assert
        assertEquals(55L, res.sessionId());
        assertTrue(res.resumed());
    }

    @Test
    @DisplayName("[Normal] complete - closes an IN_PROGRESS session and delegates to support")
    void complete_whenInProgress_shouldMarkCompleted() {
        // Arrange
        QuestionPracticeSession session = QuestionPracticeSession.builder().sessionId(55L).status("IN_PROGRESS").build();
        ModulePracticeResponses.SessionDetail detail = new ModulePracticeResponses.SessionDetail(
                55L, 10L, "OOP", 5L, "CS", "ALL", 5, 5, 4, "COMPLETED",
                null, null, null, 120, false, null, null, List.of()
        );
        when(sessionRepository.lockOwned(55L, 100L)).thenReturn(Optional.of(session));
        doNothing().when(support).requireSessionAccess(100L, session);
        when(support.detailOf(session, false)).thenReturn(detail);

        // Act
        ModulePracticeResponses.SessionDetail res = service.complete(100L, 55L);

        // Assert
        assertEquals("COMPLETED", session.getStatus());
        assertNotNull(session.getCompletedAt());
        assertEquals("COMPLETED", res.status());
    }

    @Test
    @DisplayName("[Abnormal] questions batch - rejects empty or oversized id lists")
    void questions_whenEmptyOrTooManyIds_shouldThrowBadRequest() {
        // Arrange
        QuestionPracticeSession session = QuestionPracticeSession.builder().sessionId(55L).status("IN_PROGRESS").build();
        when(sessionRepository.findOwned(55L, 100L)).thenReturn(Optional.of(session));
        doNothing().when(support).requireSessionAccess(100L, session);

        // Empty list
        assertThrows(BaseException.class, () -> service.questions(100L, 55L, List.of()));
        // > 20 items
        List<Long> twentyOne = java.util.stream.LongStream.rangeClosed(1, 21).boxed().toList();
        assertThrows(BaseException.class, () -> service.questions(100L, 55L, twentyOne));
    }

    @Test
    @DisplayName("[Normal] reviewQuestions - returns paged review items for general scope")
    void reviewQuestions_whenGeneralScope_shouldReturnPage() {
        // Arrange
        Course course = Course.builder().courseId(5L).title("CS").build();
        PracticeScope scope = PracticeScope.general(course);
        when(support.requireGeneralScope(100L, 5L)).thenReturn(scope);
        when(progressRepository.findGeneralReviewQuestions(eq(100L), eq(5L), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));

        // Act
        Page<ModulePracticeResponses.ReviewItem> page = service.generalReviewQuestions(100L, 5L, 0, 10);

        // Assert
        assertTrue(page.isEmpty());
    }

    @Test
    @DisplayName("[Normal] resetProgress - resets module practice progress and returns deleted counts")
    void resetProgress_whenModuleExists_shouldDeleteProgressAndReturnResult() {
        // Arrange
        Course course = Course.builder().courseId(5L).title("CS").build();
        Module module = Module.builder().moduleId(10L).title("OOP").course(course).build();
        PracticeScope scope = PracticeScope.ofModule(module);
        when(support.requireModuleScope(100L, 10L)).thenReturn(scope);
        when(sessionRepository.deleteByUserIdAndModuleId(100L, 10L)).thenReturn(2);
        when(progressRepository.deleteByUserIdAndModuleId(100L, 10L)).thenReturn(7);

        // Act
        ModulePracticeResponses.ResetResult res = service.resetProgress(100L, 10L);

        // Assert
        assertEquals(2, res.deletedSessions());
        assertEquals(7, res.deletedProgressRecords());
    }

    @Test
    @DisplayName("[Normal] result & question - returns session result summary and single question view")
    void resultAndQuestion_whenSessionExists_shouldReturnViews() {
        Course course = Course.builder().courseId(5L).title("CS").build();
        Module module = Module.builder().moduleId(10L).title("OOP").course(course).build();
        QuestionPracticeSession session = QuestionPracticeSession.builder()
                .sessionId(77L).course(course).module(module).mode("ALL").status("COMPLETED")
                .questionCount(2).answeredCount(2).correctCount(1).durationSeconds(120).build();
        Question q = Question.builder().questionId(1L).questionType("SINGLE_CHOICE").build();
        QuestionPracticeSessionQuestion sq = QuestionPracticeSessionQuestion.builder()
                .sessionQuestionId(201L).session(session).question(q).orderIndex(1).build();

        when(sessionRepository.findOwned(77L, 100L)).thenReturn(Optional.of(session));
        doNothing().when(support).requireSessionAccess(100L, session);
        when(sessionQuestionRepository.findPaperBySessionId(77L)).thenReturn(List.of(sq));
        when(answerRepository.summarizeSession(77L)).thenReturn(java.util.Collections.singletonList(new Object[]{1L, 1L, 1L, 0L}));
        when(answerRepository.findBySessionQuestion_SessionQuestionIdOrderByAttemptNumberAsc(201L)).thenReturn(List.of());
        when(support.moduleIdOf(session)).thenReturn(10L);
        when(support.moduleTitleOf(session)).thenReturn("OOP");
        when(support.questionViewOf(eq(sq), anyInt(), anyInt(), anyList(), anyBoolean())).thenReturn(
                mock(ModulePracticeResponses.QuestionView.class));
        when(support.questionViewOf(eq(sq), anyInt(), anyInt(), anyList(), anyBoolean(), any())).thenReturn(
                mock(ModulePracticeResponses.QuestionView.class));

        ModulePracticeResponses.Result res = service.result(100L, 77L, false);
        assertEquals(77L, res.sessionId());
        assertEquals(1, res.questions().size());

        when(sessionQuestionRepository.findInSession(77L, 201L)).thenReturn(Optional.of(sq));
        assertNotNull(service.question(100L, 77L, 201L));
    }

    @Test
    @DisplayName("[Normal] startOrResume - creates new ALL-mode session when no open session exists")
    void startOrResume_whenNoOpenSession_shouldCreateNewSession() {
        Course course = Course.builder().courseId(5L).title("CS").build();
        Module module = Module.builder().moduleId(10L).title("OOP").course(course).build();
        PracticeScope scope = PracticeScope.ofModule(module);
        Question q1 = Question.builder().questionId(1L).questionType("SINGLE_CHOICE").scoringVersion(1).lockVersion(1L).build();
        QuestionPracticeSession saved = QuestionPracticeSession.builder()
                .sessionId(88L).course(course).module(module).mode("ALL").status("IN_PROGRESS").questionCount(1).build();
        ModulePracticeResponses.SessionDetail detail = new ModulePracticeResponses.SessionDetail(
                88L, 10L, "OOP", 5L, "CS", "ALL", 1, 0, 0, "IN_PROGRESS",
                null, null, null, 0, false, null, null, List.of());

        when(support.requireModuleScope(100L, 10L)).thenReturn(scope);
        when(sessionRepository.findFirstByUser_UserIdAndModule_ModuleIdAndStatusOrderBySessionIdDesc(
                100L, 10L, QuestionPracticeSession.STATUS_IN_PROGRESS)).thenReturn(Optional.empty());
        when(questionRepository.findPracticeDrawableIds(10L)).thenReturn(List.of(1L));
        when(userRepository.getReferenceById(100L)).thenReturn(User.builder().userId(100L).build());
        when(sessionRepository.saveAndFlush(any(QuestionPracticeSession.class))).thenReturn(saved);
        when(questionRepository.findAllWithGroupByQuestionIdIn(anyCollection())).thenReturn(List.of(q1));
        when(paperFactory.key(eq(q1), anyList())).thenReturn(new com.examprep.dto.attempt.Snapshots.KeySnapshot(
                List.of(1L), null, null, null, null, null));
        when(paperFactory.display(eq(q1), any(), anyList(), anyInt(), any(), any())).thenReturn(
                new com.examprep.dto.attempt.Snapshots.DisplayQuestion(1L, 1, "SINGLE_CHOICE", "Q1", List.of(), null, null, null));
        when(support.freezeDisplay(eq(q1), any(), anyList())).thenReturn("{}");
        when(paperFactory.write(any())).thenReturn("{}");
        when(sessionQuestionRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));
        when(support.detailOf(saved, false)).thenReturn(detail);

        ModulePracticeResponses.SessionDetail res = service.startOrResume(
                100L, 10L, new ModulePracticeRequests.StartSession(1, "ALL", null, null));
        assertEquals(88L, res.sessionId());
        assertFalse(res.resumed());
    }

    @Test
    @DisplayName("[Normal] questions - loads batch question views including CODE and bookmark flags")
    void questions_whenValid_shouldReturnBatchViews() {
        Course course = Course.builder().courseId(5L).title("CS").build();
        Module module = Module.builder().moduleId(10L).title("OOP").course(course).build();
        QuestionPracticeSession session = QuestionPracticeSession.builder()
                .sessionId(88L).course(course).module(module).mode("ALL").status("IN_PROGRESS").questionCount(2).answeredCount(0).build();
        Question q1 = Question.builder().questionId(1L).questionType("SINGLE_CHOICE").content("Q1").build();
        Question q2 = Question.builder().questionId(2L).questionType("CODE").content("Q2").build();
        QuestionPracticeSessionQuestion sq1 = QuestionPracticeSessionQuestion.builder().sessionQuestionId(11L).session(session).question(q1).build();
        QuestionPracticeSessionQuestion sq2 = QuestionPracticeSessionQuestion.builder().sessionQuestionId(12L).session(session).question(q2).build();

        when(sessionRepository.findOwned(88L, 100L)).thenReturn(Optional.of(session));
        when(sessionQuestionRepository.findInSessionByIds(88L, List.of(11L, 12L))).thenReturn(List.of(sq1, sq2));
        when(answerRepository.findBySessionQuestionIds(List.of(11L, 12L))).thenReturn(List.of());
        when(reviewRepository.findBookmarkedQuestionIdsIn(eq(100L), anyList())).thenReturn(List.of(1L));
        when(codeConfigRepository.findAllById(List.of(2L))).thenReturn(List.of(com.examprep.entities.CodeQuestionConfig.builder().questionId(2L).build()));
        when(codeFixtureRepository.findByQuestionIds(List.of(2L))).thenReturn(List.of(
                com.examprep.entities.CodeTestCase.builder().question(q2).hidden(false).inputData("1").expectedOutput("2").build()
        ));
        ModulePracticeResponses.QuestionView v1 = mock(ModulePracticeResponses.QuestionView.class);
        ModulePracticeResponses.QuestionView v2 = mock(ModulePracticeResponses.QuestionView.class);
        when(support.questionViewOf(eq(sq1), anyInt(), anyInt(), anyList(), eq(true), isNull())).thenReturn(v1);
        when(support.questionViewOf(eq(sq2), anyInt(), anyInt(), anyList(), eq(false), any())).thenReturn(v2);

        List<ModulePracticeResponses.QuestionView> views = service.questions(100L, 88L, List.of(11L, 12L));
        assertEquals(2, views.size());
    }

    @Test
    @DisplayName("[Normal] startOrResume - creates WRONG and TARGET mode sessions from review/target pools")
    void startOrResume_whenWrongAndTargetModes_shouldDrawFromExpectedPools() {
        Course course = Course.builder().courseId(5L).title("CS").build();
        Module module = Module.builder().moduleId(10L).title("OOP").course(course).build();
        PracticeScope scope = PracticeScope.ofModule(module);
        Question q1 = Question.builder().questionId(1L).questionType("SINGLE_CHOICE").scoringVersion(1).lockVersion(1L).build();
        QuestionPracticeSession saved = QuestionPracticeSession.builder()
                .sessionId(89L).course(course).module(module).mode("WRONG").status("IN_PROGRESS").questionCount(1).build();
        ModulePracticeResponses.SessionDetail detail = new ModulePracticeResponses.SessionDetail(
                89L, 10L, "OOP", 5L, "CS", "WRONG", 1, 0, 0, "IN_PROGRESS",
                null, null, null, 0, false, null, null, List.of());

        when(support.requireModuleScope(100L, 10L)).thenReturn(scope);
        when(sessionRepository.findFirstByUser_UserIdAndModule_ModuleIdAndStatusOrderBySessionIdDesc(
                100L, 10L, QuestionPracticeSession.STATUS_IN_PROGRESS)).thenReturn(Optional.empty());
        when(questionRepository.findPracticeDrawableIds(10L)).thenReturn(List.of(1L));
        when(progressRepository.findReviewQuestionIds(100L, 10L)).thenReturn(List.of(1L));
        when(userRepository.getReferenceById(100L)).thenReturn(User.builder().userId(100L).build());
        when(sessionRepository.saveAndFlush(any(QuestionPracticeSession.class))).thenReturn(saved);
        when(questionRepository.findAllWithGroupByQuestionIdIn(anyCollection())).thenReturn(List.of(q1));
        when(paperFactory.key(eq(q1), anyList())).thenReturn(new com.examprep.dto.attempt.Snapshots.KeySnapshot(
                List.of(1L), null, null, null, null, null));
        when(paperFactory.display(eq(q1), any(), anyList(), anyInt(), any(), any())).thenReturn(
                new com.examprep.dto.attempt.Snapshots.DisplayQuestion(1L, 1, "SINGLE_CHOICE", "Q1", List.of(), null, null, null));
        when(support.freezeDisplay(eq(q1), any(), anyList())).thenReturn("{}");
        when(paperFactory.write(any())).thenReturn("{}");
        when(sessionQuestionRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));
        when(support.detailOf(saved, false)).thenReturn(detail);

        ModulePracticeResponses.SessionDetail wrongRes = service.startOrResume(
                100L, 10L, new ModulePracticeRequests.StartSession(1, "WRONG", null, null));
        assertEquals("WRONG", wrongRes.mode());

        when(questionRepository.findTargetDrawableIds(10L, "EASY", true, List.of("SINGLE_CHOICE"))).thenReturn(List.of(1L));
        ModulePracticeResponses.SessionDetail targetRes = service.startOrResume(
                100L, 10L, new ModulePracticeRequests.StartSession(1, "TARGET", "EASY", List.of("SINGLE_CHOICE")));
        assertEquals(89L, targetRes.sessionId());
    }
}
