package com.examprep.services.student;

import com.examprep.dto.PageResponse;
import com.examprep.dto.student.PracticeDtos;
import com.examprep.dto.student.QuestionCandidate;
import com.examprep.entities.Course;
import com.examprep.entities.Exam;
import com.examprep.entities.Module;
import com.examprep.entities.User;
import com.examprep.exceptions.BadRequestException;
import com.examprep.exceptions.BaseException;
import com.examprep.exceptions.ForbiddenException;
import com.examprep.repositories.AttemptAnswerRepository;
import com.examprep.repositories.CourseRepository;
import com.examprep.repositories.EnrollmentRepository;
import com.examprep.repositories.ExamAttemptRepository;
import com.examprep.repositories.ExamQuestionRepository;
import com.examprep.repositories.ExamRepository;
import com.examprep.repositories.ModuleRepository;
import com.examprep.repositories.QuestionRepository;
import com.examprep.repositories.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PracticeExamServiceTest {

    @Mock private ExamRepository examRepository;
    @Mock private ExamQuestionRepository examQuestionRepository;
    @Mock private ExamAttemptRepository attemptRepository;
    @Mock private AttemptAnswerRepository answerRepository;
    @Mock private ModuleRepository moduleRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private EnrollmentRepository enrollmentRepository;
    @Mock private QuestionRepository questionRepository;
    @Mock private UserRepository userRepository;
    @Mock private StudyPlanner studyPlanner;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private PracticeExamService service;

    @BeforeEach
    void setUp() {
        service = new PracticeExamService(
                examRepository, examQuestionRepository, attemptRepository,
                answerRepository, moduleRepository, courseRepository,
                enrollmentRepository, questionRepository, userRepository,
                studyPlanner, objectMapper
        );
    }

    @Test
    @DisplayName("[Normal] create - builds custom QUIZ practice exam from matching question pool")
    void create_whenCustomQuizHasEnoughQuestions_shouldCreatePracticeExam() {
        // Arrange
        Course course = Course.builder().courseId(5L).isPublished(true).build();
        Module mod = Module.builder().moduleId(10L).course(course).status(Module.STATUS_VISIBLE).build();
        User student = User.builder().userId(100L).build();
        List<QuestionCandidate> pool = List.of(
                new QuestionCandidate(1L, 10L, "OOP", "EASY", "SINGLE_CHOICE", "Q1"),
                new QuestionCandidate(2L, 10L, "OOP", "MEDIUM", "SINGLE_CHOICE", "Q2")
        );

        when(courseRepository.existsById(5L)).thenReturn(true);
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(true);
        when(moduleRepository.findById(10L)).thenReturn(Optional.of(mod));
        when(questionRepository.findPracticeCandidates(eq(5L), anyList(), eq(false), anyCollection(), isNull()))
                .thenReturn(pool);
        when(courseRepository.getReferenceById(5L)).thenReturn(course);
        when(examRepository.save(any(Exam.class))).thenAnswer(inv -> {
            Exam e = inv.getArgument(0);
            e.setExamId(99L);
            return e;
        });

        PracticeDtos.Create req = new PracticeDtos.Create(
                5L, 2, 15, "QUIZ", List.of(10L), null, "My Practice", "EXAM", null, "CUSTOM", null
        );

        // Act
        PracticeDtos.Created created = service.create(100L, req);

        // Assert
        assertEquals(99L, created.examId());
        assertEquals("My Practice", created.title());
        assertEquals(2, created.questionCount());
        assertEquals(15, created.durationMinutes());
        verify(examQuestionRepository, times(1)).saveAll(anyList());
    }

    @Test
    @DisplayName("[Abnormal] create - throws ForbiddenException when not enrolled and BaseException when pool is too small")
    void create_whenNotEnrolledOrInsufficientPool_shouldThrow() {
        // Not enrolled
        when(courseRepository.existsById(5L)).thenReturn(true);
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(false);
        PracticeDtos.Create req = new PracticeDtos.Create(5L, 5, 10, "QUIZ", null, null, null, "EXAM", null, "CUSTOM", null);
        assertThrows(ForbiddenException.class, () -> service.create(100L, req));

        // Insufficient pool
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(true);
        when(questionRepository.findPracticeCandidates(eq(5L), anyList(), eq(true), eq(List.of(-1L)), isNull()))
                .thenReturn(List.of());
        assertThrows(BaseException.class, () -> service.create(100L, req));
    }

    @Test
    @DisplayName("[Abnormal] create - throws BadRequestException when EXAM mode omits durationMinutes")
    void create_whenExamModeWithoutDuration_shouldThrowBadRequest() {
        // Arrange
        when(courseRepository.existsById(5L)).thenReturn(true);
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(true);
        when(questionRepository.findPracticeCandidates(eq(5L), anyList(), eq(true), eq(List.of(-1L)), isNull()))
                .thenReturn(List.of(new QuestionCandidate(1L, null, null, "EASY", "SINGLE_CHOICE", "Q1")));
        PracticeDtos.Create req = new PracticeDtos.Create(5L, 1, null, "QUIZ", null, null, null, "EXAM", null, "CUSTOM", null);

        // Act & Assert
        assertThrows(BadRequestException.class, () -> service.create(100L, req));
    }

    @Test
    @DisplayName("[Normal] createFixMistake - creates PRACTICE exam prioritizing requested questionIds")
    void createFixMistake_whenValid_shouldCreatePracticeExam() {
        // Arrange
        Course course = Course.builder().courseId(5L).isPublished(true).build();
        User student = User.builder().userId(100L).build();
        when(courseRepository.existsById(5L)).thenReturn(true);
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(true);
        when(questionRepository.findPracticeCandidates(eq(5L), anyList(), eq(true), eq(List.of(-1L)), isNull()))
                .thenReturn(List.of(new QuestionCandidate(10L, null, null, "EASY", "SINGLE_CHOICE", "Q10")));
        when(courseRepository.getReferenceById(5L)).thenReturn(course);
        when(examRepository.save(any(Exam.class))).thenAnswer(inv -> {
            Exam e = inv.getArgument(0);
            e.setExamId(88L);
            return e;
        });

        PracticeDtos.FixMistakeRequest req = new PracticeDtos.FixMistakeRequest(
                5L, "Fix Loops", List.of(10L), null, 1, "Missed edge case"
        );

        // Act
        PracticeDtos.FixMistakeCreated res = service.createFixMistake(100L, req);

        // Assert
        assertEquals(88L, res.examId());
        assertEquals(1, res.questionCount());
        assertEquals("Missed edge case", res.misconceptionNote());
    }

    @Test
    @DisplayName("[Normal] create - allocates per module using moduleQuestionCounts in PRACTICE mode")
    void create_whenModuleQuestionCounts_shouldAllocatePerModule() {
        Course course = Course.builder().courseId(5L).isPublished(true).build();
        Module mod = Module.builder().moduleId(10L).course(course).status(Module.STATUS_VISIBLE).build();
        List<QuestionCandidate> pool = List.of(
                new QuestionCandidate(1L, 10L, "OOP", "EASY", "ESSAY", "Q1"),
                new QuestionCandidate(2L, 10L, "OOP", "HARD", "ESSAY", "Q2")
        );
        when(courseRepository.existsById(5L)).thenReturn(true);
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(true);
        when(moduleRepository.findById(10L)).thenReturn(Optional.of(mod));
        when(questionRepository.findPracticeCandidates(eq(5L), anyList(), eq(false), eq(List.of(10L)), isNull())).thenReturn(pool);
        when(courseRepository.getReferenceById(5L)).thenReturn(course);
        when(examRepository.save(any(Exam.class))).thenAnswer(inv -> {
            Exam e = inv.getArgument(0);
            e.setExamId(77L);
            return e;
        });

        PracticeDtos.Create req = new PracticeDtos.Create(
                5L, null, null, "ESSAY", null, null, null, "PRACTICE",
                List.of(new PracticeDtos.ModuleQuestionCount(10L, 1)), "CUSTOM", null);
        PracticeDtos.Created created = service.create(100L, req);
        assertEquals(77L, created.examId());
        assertEquals(1, created.questionCount());
        assertNull(created.durationMinutes());
    }

    @Test
    @DisplayName("[Normal] plan - computes smart split breakdown across modules")
    void plan_whenSmartAllocation_shouldReturnModuleBreakdown() {
        List<QuestionCandidate> pool = List.of(
                new QuestionCandidate(1L, 10L, "M1", "EASY", "SINGLE_CHOICE", "Q1"),
                new QuestionCandidate(2L, 10L, "M1", "MEDIUM", "SINGLE_CHOICE", "Q2")
        );
        when(courseRepository.existsById(5L)).thenReturn(true);
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(true);
        when(questionRepository.findPracticeCandidates(eq(5L), anyList(), eq(true), eq(List.of(-1L)), isNull())).thenReturn(pool);
        StudyPlanner.Profile profile = new StudyPlanner.Profile(10L, "Module 1", 2, 1, 1, 1, pool);
        when(studyPlanner.snapshot(100L, 5L, pool))
                .thenReturn(new StudyPlanner.Snapshot(List.of(profile), java.util.Map.of(), java.util.Set.of()));

        PracticeDtos.Create req = new PracticeDtos.Create(5L, 2, 10, "MIXED", null, null, null, "EXAM", null, "SMART", 10L);
        PracticeDtos.Plan plan = service.plan(100L, req);
        assertEquals(2, plan.questionCount());
        assertEquals(1, plan.modules().size());
        assertEquals("Module 1", plan.modules().get(0).name());
    }

    @Test
    @DisplayName("[Normal] list - returns paged practice exams with attempt stats and parsed config")
    void list_whenValid_shouldReturnPagedItemsWithStats() {
        Exam e = Exam.builder().examId(50L).title("Mock Practice").durationMinutes(20)
                .practiceConfig("{\"examType\":\"QUIZ\",\"questionCount\":5,\"difficulty\":\"EASY\",\"moduleIds\":[10]}")
                .createdAt(java.time.Instant.now()).build();
        when(examRepository.findPracticeExams(eq(100L), any(Pageable.class))).thenReturn(new PageImpl<>(List.of(e)));
        when(attemptRepository.findAttemptStatsByExamIds(List.of(50L), 100L))
                .thenReturn(List.<Object[]>of(new Object[]{50L, java.math.BigDecimal.valueOf(8.5), 2L}));

        PageResponse<PracticeDtos.Item> page = service.list(100L, 0, 10);
        assertEquals(1, page.getContent().size());
        assertEquals("QUIZ", page.getContent().get(0).examType());
        assertEquals(2L, page.getContent().get(0).attemptCount());
        assertThrows(BadRequestException.class, () -> service.list(100L, -1, 10));
    }

    @Test
    @DisplayName("[Normal] delete - soft-deletes own active practice exam and rejects foreign owner")
    void delete_whenOwner_shouldArchiveExamAndRejectForeignOwner() {
        User owner = User.builder().userId(100L).build();
        Exam exam = Exam.builder().examId(50L).createdBy(owner).mode(Exam.MODE_PRACTICE_EXAM).status("PUBLISHED").build();
        when(examRepository.findById(50L)).thenReturn(Optional.of(exam));

        assertThrows(ForbiddenException.class, () -> service.delete(999L, 50L));
        service.delete(100L, 50L);
        assertEquals("ARCHIVED", exam.getStatus());
    }

    @Test
    @DisplayName("[Normal] wrongQuestions - returns display snapshots of wrong answers for submitted attempt")
    void wrongQuestions_whenSubmittedAttemptHasWrongAnswer_shouldReturnItems() {
        User owner = User.builder().userId(100L).build();
        Exam exam = Exam.builder().examId(50L).maxScore(java.math.BigDecimal.TEN).build();
        com.examprep.entities.ExamAttempt attempt = com.examprep.entities.ExamAttempt.builder()
                .attemptId(70L).user(owner).exam(exam).status("SUBMITTED").build();
        com.examprep.entities.Question q = com.examprep.entities.Question.builder().questionId(11L).build();
        com.examprep.entities.AttemptAnswer wrongAns = com.examprep.entities.AttemptAnswer.builder()
                .attemptAnswerId(1L).attempt(attempt).question(q).isCorrect(false)
                .weightSnapshot(java.math.BigDecimal.ONE)
                .displaySnapshot("{\"content\":\"What is 2+2?\"}").build();

        when(attemptRepository.findById(70L)).thenReturn(Optional.of(attempt));
        when(answerRepository.findByAttemptIdOrdered(70L)).thenReturn(List.of(wrongAns));

        List<com.fasterxml.jackson.databind.JsonNode> items = service.wrongQuestions(100L, 70L);
        assertEquals(1, items.size());
        assertEquals(11L, items.get(0).get("questionId").asLong());
    }

    @Test
    @DisplayName("[Normal] create - builds SMART practice exam using StudyPlanner allocation")
    void create_whenSmartAllocation_shouldDrawAndCreateExam() {
        Course course = Course.builder().courseId(5L).isPublished(true).build();
        List<QuestionCandidate> pool = List.of(
                new QuestionCandidate(1L, 10L, "M1", "EASY", "SINGLE_CHOICE", "Q1"),
                new QuestionCandidate(2L, 10L, "M1", "MEDIUM", "SINGLE_CHOICE", "Q2")
        );
        when(courseRepository.existsById(5L)).thenReturn(true);
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(true);
        when(questionRepository.findPracticeCandidates(eq(5L), anyList(), eq(true), eq(List.of(-1L)), isNull())).thenReturn(pool);
        StudyPlanner.Profile profile = new StudyPlanner.Profile(10L, "Module 1", 2, 1, 1, 1, pool);
        when(studyPlanner.snapshot(100L, 5L, pool))
                .thenReturn(new StudyPlanner.Snapshot(List.of(profile), java.util.Map.of(), java.util.Set.of()));
        when(courseRepository.getReferenceById(5L)).thenReturn(course);
        when(examRepository.save(any(Exam.class))).thenAnswer(inv -> {
            Exam e = inv.getArgument(0);
            e.setExamId(95L);
            return e;
        });

        PracticeDtos.Create req = new PracticeDtos.Create(
                5L, 2, 15, "QUIZ", null, null, null, "EXAM", null, "SMART", null);
        PracticeDtos.Created created = service.create(100L, req);
        assertEquals(95L, created.examId());
        assertEquals(2, created.questionCount());
        assertEquals("Personalized practice", created.title());
    }
}
