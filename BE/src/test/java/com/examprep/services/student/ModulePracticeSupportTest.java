package com.examprep.services.student;

import com.examprep.dto.attempt.Snapshots;
import com.examprep.dto.practice.ModulePracticeResponses;
import com.examprep.entities.AnswerOption;
import com.examprep.entities.CodeQuestionConfig;
import com.examprep.entities.CodeTestCase;
import com.examprep.entities.Course;
import com.examprep.entities.Module;
import com.examprep.entities.Question;
import com.examprep.entities.QuestionPracticeAnswer;
import com.examprep.entities.QuestionPracticeProgress;
import com.examprep.entities.QuestionPracticeSession;
import com.examprep.entities.QuestionPracticeSessionQuestion;
import com.examprep.exceptions.ForbiddenException;
import com.examprep.exceptions.ResourceNotFoundException;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import java.math.BigDecimal;
import java.time.Instant;
import com.examprep.repositories.CodeQuestionConfigRepository;
import com.examprep.repositories.CodeTestCaseRepository;
import com.examprep.repositories.CourseRepository;
import com.examprep.repositories.EnrollmentRepository;
import com.examprep.repositories.ModuleRepository;
import com.examprep.repositories.QuestionMediaRepository;
import com.examprep.repositories.QuestionPracticeAnswerRepository;
import com.examprep.repositories.QuestionPracticeProgressRepository;
import com.examprep.repositories.QuestionPracticeSessionQuestionRepository;
import com.examprep.repositories.QuestionRepository;
import com.examprep.services.AttemptPaperFactory;
import com.examprep.services.CodeAnswerJudge;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ModulePracticeSupportTest {

    @Mock private ModuleRepository moduleRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private EnrollmentRepository enrollmentRepository;
    @Mock private QuestionRepository questionRepository;
    @Mock private QuestionPracticeSessionQuestionRepository sessionQuestionRepository;
    @Mock private QuestionPracticeAnswerRepository answerRepository;
    @Mock private QuestionPracticeProgressRepository progressRepository;
    @Mock private QuestionMediaRepository mediaRepository;
    @Mock private CodeQuestionConfigRepository codeConfigRepository;
    @Mock private CodeTestCaseRepository codeFixtureRepository;
    @Mock private CodeAnswerJudge codeJudge;
    @Mock private AttemptPaperFactory paperFactory;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private ModulePracticeSupport support;

    @BeforeEach
    void setUp() {
        support = new ModulePracticeSupport(
                moduleRepository, courseRepository, enrollmentRepository, questionRepository,
                sessionQuestionRepository, answerRepository, progressRepository, mediaRepository,
                codeConfigRepository, codeFixtureRepository, codeJudge, paperFactory, objectMapper
        );
    }

    @Test
    @DisplayName("[Normal] requireModuleScope - returns PracticeScope for visible module and enrolled student")
    void requireModuleScope_whenVisibleAndEnrolled_shouldReturnScope() {
        // Arrange
        Course course = Course.builder().courseId(5L).title("Java").build();
        Module mod = Module.builder().moduleId(10L).title("OOP").course(course).status(Module.STATUS_VISIBLE).build();
        when(moduleRepository.findById(10L)).thenReturn(Optional.of(mod));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(true);

        // Act
        PracticeScope scope = support.requireModuleScope(100L, 10L);

        // Assert
        assertEquals(10L, scope.moduleId());
        assertEquals("OOP", scope.moduleTitle());
        assertFalse(scope.isGeneral());
    }

    @Test
    @DisplayName("[Abnormal] requireModuleScope - throws ResourceNotFoundException for hidden module and ForbiddenException when not enrolled")
    void requireModuleScope_whenHiddenOrNotEnrolled_shouldThrow() {
        // Hidden module
        Course course = Course.builder().courseId(5L).build();
        Module hidden = Module.builder().moduleId(10L).course(course).status(Module.STATUS_HIDDEN).build();
        when(moduleRepository.findById(10L)).thenReturn(Optional.of(hidden));
        assertThrows(ResourceNotFoundException.class, () -> support.requireModuleScope(100L, 10L));

        // Not enrolled
        Module visible = Module.builder().moduleId(10L).course(course).status(Module.STATUS_VISIBLE).build();
        when(moduleRepository.findById(10L)).thenReturn(Optional.of(visible));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(false);
        assertThrows(ForbiddenException.class, () -> support.requireModuleScope(100L, 10L));
    }

    @Test
    @DisplayName("[Normal] detailOf - maps session and paper rows into SessionDetail")
    void detailOf_whenSessionHasPaper_shouldReturnSessionDetail() {
        // Arrange
        Course course = Course.builder().courseId(5L).title("Java").build();
        QuestionPracticeSession session = QuestionPracticeSession.builder()
                .sessionId(55L).course(course).mode("ALL").status("IN_PROGRESS")
                .questionCount(1).answeredCount(0).correctCount(0).durationSeconds(0).build();
        Question q = Question.builder().questionId(20L).questionType("SINGLE_CHOICE").build();
        QuestionPracticeSessionQuestion sq = QuestionPracticeSessionQuestion.builder()
                .sessionQuestionId(101L).session(session).question(q).orderIndex(1).attemptCount(0).build();

        when(sessionQuestionRepository.findPaperBySessionId(55L)).thenReturn(List.of(sq));
        when(sessionQuestionRepository.findNextUnanswered(eq(55L), any())).thenReturn(List.of());

        // Act
        ModulePracticeResponses.SessionDetail detail = support.detailOf(session, true);

        // Assert
        assertEquals(55L, detail.sessionId());
        assertEquals("General", detail.moduleTitle());
        assertTrue(detail.resumed());
        assertEquals(1, detail.questions().size());
    }

    @Test
    @DisplayName("[Normal] freezeDisplay, questionViewOf, codeViewOf, and correctAnswerOf - builds question views")
    void viewsAndCorrectAnswers_whenMcqAndCode_shouldBuildCorrectly() {
        Course course = Course.builder().courseId(5L).title("Java").build();
        Module mod = Module.builder().moduleId(10L).title("OOP").course(course).build();
        QuestionPracticeSession session = QuestionPracticeSession.builder()
                .sessionId(55L).course(course).module(mod).mode("ALL").status("IN_PROGRESS")
                .questionCount(2).answeredCount(0).correctCount(0).durationSeconds(0).build();

        Question mcq = Question.builder().questionId(20L).course(course).module(mod).questionType("SINGLE_CHOICE")
                .content("What is OOP?").difficulty("EASY").aiExplanation("Exp").scoringVersion(1).build();
        Snapshots.DisplayQuestion disp = new Snapshots.DisplayQuestion(
                20L, 1, "SINGLE_CHOICE", "What is OOP?",
                List.of(new Snapshots.DisplayOption(1L, "Paradigm")), null, null, null);

        String frozen = support.freezeDisplay(mcq, disp);
        assertTrue(frozen.contains("What is OOP?"));

        QuestionPracticeSessionQuestion sq = QuestionPracticeSessionQuestion.builder()
                .sessionQuestionId(101L).session(session).question(mcq).orderIndex(1)
                .displaySnapshot(frozen)
                .keySnapshot("{\"questionType\":\"SINGLE_CHOICE\",\"correctOptionIds\":[1]}")
                .build();

        ModulePracticeResponses.QuestionView qv = support.questionViewOf(sq, 1, 2, List.of(), true);
        assertEquals(20L, qv.questionId());
        assertEquals("What is OOP?", qv.content());

        CodeQuestionConfig cfg = CodeQuestionConfig.builder().questionId(30L).allowedLanguages("[\"java\"]").codeTemplate("class Solution {}").timeLimitMs(2000).memoryLimitKb(65536).build();
        CodeTestCase tc = CodeTestCase.builder().testCaseId(1L).inputData("1").expectedOutput("2").hidden(false).build();
        when(codeConfigRepository.findById(30L)).thenReturn(Optional.of(cfg));
        when(codeFixtureRepository.findByQuestionQuestionIdOrderByOrderIndexAscTestCaseIdAsc(30L)).thenReturn(List.of(tc));
        when(codeJudge.language(cfg)).thenReturn("java");

        ModulePracticeResponses.CodeView cv = support.codeViewOf(cfg, List.of(tc));
        assertEquals(List.of("java"), cv.languages());
        assertEquals("1", cv.sampleInput());
        assertNotNull(support.codeReference(30L));
    }

    @Test
    @DisplayName("[Normal] refreshProgress & refreshCounters - updates student mastery and session counters")
    void refreshProgressAndCounters_whenAnswered_shouldUpdateCompetency() {
        Course course = Course.builder().courseId(5L).build();
        Module mod = Module.builder().moduleId(10L).course(course).build();
        com.examprep.entities.User student = com.examprep.entities.User.builder().userId(100L).build();
        QuestionPracticeSession session = QuestionPracticeSession.builder()
                .sessionId(55L).user(student).course(course).module(mod).mode("ALL").status("IN_PROGRESS")
                .startedAt(Instant.now().minusSeconds(60))
                .questionCount(1).answeredCount(0).correctCount(0).durationSeconds(0).build();
        Question q = Question.builder().questionId(20L).course(course).module(mod).questionType("SINGLE_CHOICE").build();
        QuestionPracticeAnswer ans = QuestionPracticeAnswer.builder()
                .isCorrect(true).gradingStatus("AUTO").answeredAt(Instant.now()).build();
        QuestionPracticeSessionQuestion sq = QuestionPracticeSessionQuestion.builder()
                .sessionQuestionId(101L).session(session).question(q).attemptCount(1).build();

        when(progressRepository.lockByUserModuleQuestion(100L, 10L, 20L)).thenReturn(Optional.empty());
        when(progressRepository.findByUser_UserIdAndModule_ModuleIdAndQuestion_QuestionId(100L, 10L, 20L)).thenReturn(Optional.empty());
        when(answerRepository.findAttemptsForProgress(100L, 10L, 20L)).thenReturn(List.of(ans));
        when(progressRepository.save(any(QuestionPracticeProgress.class))).thenAnswer(inv -> inv.getArgument(0));
        when(sessionQuestionRepository.countAnsweredAndCorrect(55L)).thenReturn(List.<Object[]>of(new Object[]{1L, 1L}));

        QuestionPracticeProgress prog = support.refreshProgress(sq);
        assertEquals(QuestionPracticeProgress.MASTERY_MASTERED, prog.getMasteryStatus());

        support.refreshCounters(session, Instant.now());
        assertEquals(1, session.getAnsweredCount());
        assertEquals(1, session.getCorrectCount());
    }

    @Test
    @DisplayName("[Normal] applyAnswer & updateCounters - updates session question and session counters in memory")
    void applyAnswerAndUpdateCounters_whenNewAndFlippedAnswers_shouldUpdateInMemory() {
        QuestionPracticeSession session = QuestionPracticeSession.builder()
                .sessionId(55L).startedAt(Instant.now().minusSeconds(30))
                .questionCount(2).answeredCount(0).correctCount(0).durationSeconds(0).build();
        QuestionPracticeSessionQuestion sq = QuestionPracticeSessionQuestion.builder().sessionQuestionId(101L).build();
        Instant now = Instant.now();
        QuestionPracticeAnswer a1 = QuestionPracticeAnswer.builder()
                .attemptNumber(1).isCorrect(true).scoreEarned(BigDecimal.ONE)
                .gradingStatus("AUTO").answeredAt(now).build();

        support.applyAnswer(sq, a1);
        support.updateCounters(session, null, false, a1, now);
        assertEquals(1, sq.getAttemptCount());
        assertEquals(1, session.getAnsweredCount());
        assertEquals(1, session.getCorrectCount());

        // Flip from true -> false on re-attempt
        QuestionPracticeAnswer a2 = QuestionPracticeAnswer.builder()
                .attemptNumber(2).isCorrect(false).scoreEarned(BigDecimal.ZERO)
                .gradingStatus("AUTO").answeredAt(now.plusSeconds(5)).build();
        support.applyAnswer(sq, a2);
        support.updateCounters(session, true, true, a2, now.plusSeconds(5));
        assertEquals(1, session.getAnsweredCount());
        assertEquals(0, session.getCorrectCount());
    }

    @Test
    @DisplayName("[Normal] questionViewOf - maps answered FILL_BLANK and MATCHING questions with correct answers")
    void questionViewOf_whenAnsweredComplexTypes_shouldIncludeCorrectAnswer() {
        Course course = Course.builder().courseId(5L).build();
        Module mod = Module.builder().moduleId(10L).course(course).build();
        QuestionPracticeSession session = QuestionPracticeSession.builder().sessionId(55L).course(course).module(mod).build();

        Question qFill = Question.builder().questionId(21L).questionType("FILL_BLANK").content("Fill")
                .aiExplanation("Exp").aiExplanationVersion(1).build();
        Snapshots.DisplayQuestion dFill = new Snapshots.DisplayQuestion(21L, 1, "FILL_BLANK", "Fill", null, null, null, null);
        Snapshots.KeySnapshot kFill = new Snapshots.KeySnapshot(List.of(), List.of(),
                List.of(new Snapshots.Blank(1, List.of("java"), false)), List.of(), null, null);
        QuestionPracticeSessionQuestion sqFill = QuestionPracticeSessionQuestion.builder()
                .sessionQuestionId(101L).session(session).question(qFill).orderIndex(1)
                .displaySnapshot("d1").keySnapshot("k1").scoringVersion(1).attemptCount(1).latestIsCorrect(true).build();
        QuestionPracticeAnswer ansFill = QuestionPracticeAnswer.builder()
                .attemptNumber(1).isCorrect(true).gradingStatus("AUTO")
                .response("{\"blanks\":{\"1\":\"java\"}}").answeredAt(Instant.now()).build();

        when(paperFactory.read("d1", Snapshots.DisplayQuestion.class)).thenReturn(dFill);
        when(paperFactory.read("k1", Snapshots.KeySnapshot.class)).thenReturn(kFill);
        when(paperFactory.readResponse("{\"blanks\":{\"1\":\"java\"}}"))
                .thenReturn(objectMapper.createObjectNode().put("1", "java"));

        ModulePracticeResponses.QuestionView qv = support.questionViewOf(sqFill, 1, 1, List.of(ansFill), false);
        assertEquals(21L, qv.questionId());
        assertNotNull(qv.correctAnswer());
        assertEquals(List.of("java"), qv.correctAnswer().blanks().get(0).accepted());
    }

    @Test
    @DisplayName("[Normal] requireSessionAccess & questionViewOf - validates ownership and builds CODE view")
    void requireSessionAccessAndCodeView_shouldValidateAndMapCode() {
        Course course = Course.builder().courseId(5L).build();
        Module mod = Module.builder().moduleId(10L).course(course).build();
        com.examprep.entities.User owner = com.examprep.entities.User.builder().userId(100L).build();
        QuestionPracticeSession session = QuestionPracticeSession.builder()
                .sessionId(55L).user(owner).course(course).module(mod).build();

        assertThrows(com.examprep.exceptions.ForbiddenException.class,
                () -> support.requireSessionAccess(999L, session));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(true);
        support.requireSessionAccess(100L, session);

        Question qCode = Question.builder().questionId(30L).questionType("CODE").content("Add").build();
        Snapshots.DisplayQuestion dCode = new Snapshots.DisplayQuestion(30L, 1, "CODE", "Add", null, null, null, null);
        Snapshots.KeySnapshot kCode = new Snapshots.KeySnapshot(List.of(), List.of(), List.of(), List.of(), null, null);
        QuestionPracticeSessionQuestion sqCode = QuestionPracticeSessionQuestion.builder()
                .sessionQuestionId(102L).session(session).question(qCode).orderIndex(1)
                .displaySnapshot("dCode").keySnapshot("kCode").scoringVersion(1).attemptCount(1).latestIsCorrect(true).build();
        QuestionPracticeAnswer ansCode = QuestionPracticeAnswer.builder()
                .attemptNumber(1).isCorrect(true).gradingStatus("AUTO")
                .response("{\"language\":\"PYTHON\",\"sourceCode\":\"print(3)\"}").answeredAt(Instant.now()).build();
        ModulePracticeResponses.CodeView cv = new ModulePracticeResponses.CodeView(
                List.of("PYTHON"), "def solve(): pass", "1 2", "3", false);

        when(paperFactory.read("dCode", Snapshots.DisplayQuestion.class)).thenReturn(dCode);
        when(paperFactory.read("kCode", Snapshots.KeySnapshot.class)).thenReturn(kCode);
        when(paperFactory.readResponse("{\"language\":\"PYTHON\",\"sourceCode\":\"print(3)\"}"))
                .thenReturn(objectMapper.createObjectNode().put("language", "PYTHON").put("sourceCode", "print(3)"));

        ModulePracticeResponses.QuestionView qv = support.questionViewOf(sqCode, 1, 1, List.of(ansCode), true, cv);
        assertEquals(30L, qv.questionId());
        assertTrue(qv.isBookmarked());
        assertNotNull(qv.code());
    }
}
