package com.examprep.services;

import com.examprep.ai.AiClient;
import com.examprep.dto.question.AnswerOptionDto;
import com.examprep.dto.question.CodeConfigDto;
import com.examprep.dto.question.QuestionBatchStatusRequest;
import com.examprep.dto.question.QuestionCreateRequest;
import com.examprep.dto.question.QuestionDetailDto;
import com.examprep.dto.question.QuestionGroupBatchCreateRequest;
import com.examprep.dto.question.QuestionGroupBatchCreateResponse;
import com.examprep.dto.QuestionGroupResponse;
import com.examprep.dto.question.QuestionListItemDto;
import com.examprep.dto.question.QuestionStatusRequest;
import com.examprep.dto.question.QuestionUpdateRequest;
import com.examprep.dto.question.TestCaseDto;
import com.examprep.entities.AnswerOption;
import com.examprep.entities.CodeQuestionConfig;
import com.examprep.entities.CodeTestCase;
import com.examprep.entities.Course;
import com.examprep.entities.Exam;
import com.examprep.entities.ExamQuestion;
import com.examprep.entities.Question;
import com.examprep.entities.QuestionGroup;
import com.examprep.entities.User;
import com.examprep.security.UserPrincipal;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.jpa.domain.Specification;
import java.util.Map;
import com.examprep.exceptions.BadRequestException;
import com.examprep.exceptions.ForbiddenException;
import com.examprep.exceptions.ResourceConflictException;
import com.examprep.exceptions.ResourceNotFoundException;
import com.examprep.repositories.AiUsageLogRepository;
import com.examprep.repositories.AnswerOptionRepository;
import com.examprep.repositories.AttemptAnswerRepository;
import com.examprep.repositories.CodeQuestionConfigRepository;
import com.examprep.repositories.CodeTestCaseRepository;
import com.examprep.repositories.CourseManagerRepository;
import com.examprep.repositories.CourseRepository;
import com.examprep.repositories.DocumentRepository;
import com.examprep.repositories.ExamConfigRepository;
import com.examprep.repositories.ExamGroupRepository;
import com.examprep.repositories.ExamQuestionRepository;
import com.examprep.repositories.ModuleRepository;
import com.examprep.repositories.QuestionGroupRepository;
import com.examprep.repositories.QuestionRepository;
import com.examprep.repositories.UserSubscriptionRepository;
import com.examprep.security.QuestionAccessPolicy;
import com.examprep.util.validation.QuestionPayload;
import com.examprep.util.validation.QuestionValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class QuestionServiceTest {

    @Mock private QuestionRepository questionRepository;
    @Mock private AnswerOptionRepository answerOptionRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private ModuleRepository moduleRepository;
    @Mock private QuestionGroupRepository questionGroupRepository;
    @Mock private CourseManagerRepository courseManagerRepository;
    @Mock private ExamQuestionRepository examQuestionRepository;
    @Mock private ExamGroupRepository examGroupRepository;
    @Mock private ExamConfigRepository examConfigRepository;
    @Mock private EntityManager entityManager;
    @Mock private AttemptAnswerRepository attemptAnswerRepository;
    @Mock private DocumentRepository documentRepository;
    @Mock private UserSubscriptionRepository userSubscriptionRepository;
    @Mock private AiUsageLogRepository aiUsageLogRepository;
    @Mock private AiClient aiClient;
    @Mock private QuestionAccessPolicy accessPolicy;
    @Mock private QuestionValidator questionValidator;
    @Mock private CodeQuestionConfigRepository codeQuestionConfigRepository;
    @Mock private CodeTestCaseRepository codeTestCaseRepository;
    @Mock private ManagerExplanationService managerExplanationService;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private QuestionServiceImpl service;
    private User manager;
    private User student;
    private Course course;

    @BeforeEach
    void setUp() {
        service = new QuestionServiceImpl(
                questionRepository, answerOptionRepository, courseRepository, moduleRepository,
                questionGroupRepository, courseManagerRepository, examQuestionRepository,
                examGroupRepository, examConfigRepository, entityManager, attemptAnswerRepository,
                documentRepository, userSubscriptionRepository, aiUsageLogRepository,
                aiClient, accessPolicy, questionValidator, objectMapper,
                codeQuestionConfigRepository, codeTestCaseRepository, managerExplanationService
        );
        manager = User.builder().userId(10L).fullName("Manager").roleName(User.ROLE_COURSE_MANAGER).build();
        student = User.builder().userId(100L).fullName("Student").roleName(User.ROLE_STUDENT).build();
        course = Course.builder().courseId(1L).title("Java Core").manager(manager).build();
    }

    @Test
    @DisplayName("[Abnormal] getQuestions - throws ForbiddenException for non-COURSE_MANAGER")
    void getQuestions_whenNotCourseManager_shouldThrowForbidden() {
        // Act & Assert
        assertThrows(ForbiddenException.class, () -> service.getQuestions(
                null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                PageRequest.of(0, 10), UserPrincipal.create(student)));
    }

    @Test
    @DisplayName("[Normal] getQuestions - returns empty page when manager owns no courses")
    void getQuestions_whenManagerHasNoCourses_shouldReturnEmptyPage() {
        // Arrange
        when(courseRepository.findCourseIdsManagedByUser(10L)).thenReturn(List.of());

        // Act
        Page<QuestionListItemDto> page = service.getQuestions(
                null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                PageRequest.of(0, 10), UserPrincipal.create(manager));

        // Assert
        assertTrue(page.isEmpty());
    }

    @Test
    @DisplayName("[Normal] createQuestionsBatch - saves valid SINGLE_CHOICE question and options")
    void createQuestionsBatch_whenValidSingleChoice_shouldSaveAndReturnDetails() {
        // Arrange
        QuestionCreateRequest req = QuestionCreateRequest.builder()
                .questionType("SINGLE_CHOICE")
                .difficulty("EASY")
                .content("What is 1 + 1?")
                .explanation("1 + 1 equals 2.")
                .options(List.of(
                        AnswerOptionDto.builder().optionText("2").isCorrect(true).orderIndex(0).build(),
                        AnswerOptionDto.builder().optionText("3").isCorrect(false).orderIndex(1).build()
                ))
                .build();

        when(questionValidator.validate(any(QuestionPayload.class), anyString())).thenReturn(List.of());
        when(questionValidator.sanitize(any())).thenAnswer(inv -> inv.getArgument(0));
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(questionRepository.findExistingContentHashes(eq(1L), anySet())).thenReturn(Set.of());
        when(questionRepository.saveAll(anyList())).thenAnswer(inv -> {
            List<Question> list = inv.getArgument(0);
            list.get(0).setQuestionId(50L);
            return list;
        });
        when(answerOptionRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));

        // Act
        List<QuestionDetailDto> created = service.createQuestionsBatch(1L, null, List.of(req), manager);

        // Assert
        assertEquals(1, created.size());
        assertEquals(50L, created.get(0).getQuestionId());
        assertEquals("INACTIVE", created.get(0).getStatus());
        assertEquals(2, created.get(0).getOptions().size());
    }

    @Test
    @DisplayName("[Abnormal] createQuestionsBatch - rejects empty batch, duplicate in DB, or non-manager")
    void createQuestionsBatch_whenInvalidBatchOrDuplicateOrUnauthorized_shouldThrow() {
        // Empty batch
        assertThrows(BadRequestException.class, () -> service.createQuestionsBatch(1L, null, List.of(), manager));
        assertThrows(BadRequestException.class, () -> service.createQuestionsBatch(null, null, List.of(new QuestionCreateRequest()), manager));

        // Duplicate in DB
        QuestionCreateRequest req = QuestionCreateRequest.builder()
                .questionType("TRUE_FALSE").content("Java is OOP.")
                .options(List.of(
                        AnswerOptionDto.builder().optionText("True").isCorrect(true).build(),
                        AnswerOptionDto.builder().optionText("False").isCorrect(false).build()
                )).build();
        when(questionValidator.validate(any(QuestionPayload.class), anyString())).thenReturn(List.of());
        when(questionValidator.sanitize(any())).thenAnswer(inv -> inv.getArgument(0));
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        String hash = service.contentHash(req);
        when(questionRepository.findExistingContentHashes(eq(1L), anySet())).thenReturn(Set.of(hash));
        assertThrows(ResourceConflictException.class, () -> service.createQuestionsBatch(1L, null, List.of(req), manager));

        // Unauthorized user
        when(courseManagerRepository.existsByCourse_CourseIdAndUser_UserId(1L, 100L)).thenReturn(false);
        assertThrows(ForbiddenException.class, () -> service.createQuestionsBatch(1L, null, List.of(req), student));
    }

    @Test
    @DisplayName("[Normal] getQuestionById - returns detail for authorized manager and rejects forbidden user")
    void getQuestionById_whenAuthorizedOrForbidden_shouldReturnOrThrow() {
        // Arrange
        Question q = Question.builder()
                .questionId(20L).course(course).questionType("SINGLE_CHOICE").content("Q20").status("ACTIVE").build();
        when(questionRepository.findActiveById(20L)).thenReturn(Optional.of(q));
        when(accessPolicy.canView(manager, q)).thenReturn(true);
        when(accessPolicy.canView(student, q)).thenReturn(false);
        when(answerOptionRepository.findByQuestion_QuestionId(20L)).thenReturn(List.of());

        // Act
        QuestionDetailDto detail = service.getQuestionById(20L, manager);

        // Assert
        assertEquals(20L, detail.getQuestionId());
        assertThrows(ForbiddenException.class, () -> service.getQuestionById(20L, student));
    }

    @Test
    @DisplayName("[Normal] deleteQuestion - soft-deletes unused question and removes DRAFT exam links")
    void deleteQuestion_whenUnused_shouldSetDeletedAtAndRemoveDraftLinks() {
        // Arrange
        Question q = Question.builder().questionId(20L).course(course).status("INACTIVE").build();
        Exam draftExam = Exam.builder().examId(5L).status("DRAFT").build();
        ExamQuestion draftLink = ExamQuestion.builder().exam(draftExam).question(q).build();

        when(questionRepository.findActiveById(20L)).thenReturn(Optional.of(q));
        when(accessPolicy.canModify(manager, q)).thenReturn(true);
        when(examQuestionRepository.findByQuestion_QuestionId(20L)).thenReturn(List.of(draftLink));
        when(examConfigRepository.findPublishedByCourseIds(Set.of(1L))).thenReturn(List.of());

        // Act
        service.deleteQuestion(20L, manager);

        // Assert
        assertNotNull(q.getDeletedAt());
        verify(examQuestionRepository, times(1)).deleteAll(List.of(draftLink));
        verify(questionRepository, times(1)).save(q);
    }

    @Test
    @DisplayName("[Abnormal] getQuestionById & deleteQuestion - throws ResourceNotFoundException when question missing")
    void getOrDeleteQuestion_whenMissing_shouldThrowNotFound() {
        // Arrange
        when(questionRepository.findActiveById(99L)).thenReturn(Optional.empty());

        // Act & Assert
        assertThrows(ResourceNotFoundException.class, () -> service.getQuestionById(99L, manager));
        assertThrows(ResourceNotFoundException.class, () -> service.deleteQuestion(99L, manager));
    }

    @Test
    @DisplayName("[Normal] duplicateQuestion - clones question and options as INACTIVE copy")
    void duplicateQuestion_whenValid_shouldCreateInactiveCopy() {
        // Arrange
        Question orig = Question.builder()
                .questionId(20L).course(course).questionType("SINGLE_CHOICE").difficulty("EASY")
                .content("Original").status("ACTIVE").aiExplanation("Expl").aiExplanationSource("MANAGER").build();
        AnswerOption opt = AnswerOption.builder().optionId(1L).question(orig).optionText("A").isCorrect(true).orderIndex(0).build();

        when(questionRepository.findActiveById(20L)).thenReturn(Optional.of(orig));
        when(accessPolicy.canView(manager, orig)).thenReturn(true);
        when(questionRepository.save(any(Question.class))).thenAnswer(inv -> {
            Question copy = inv.getArgument(0);
            copy.setQuestionId(21L);
            return copy;
        });
        when(answerOptionRepository.findByQuestion_QuestionId(20L)).thenReturn(List.of(opt));
        when(answerOptionRepository.saveAll(anyList())).thenAnswer(inv -> {
            List<AnswerOption> list = inv.getArgument(0);
            list.get(0).setOptionId(2L);
            return list;
        });

        // Act
        QuestionDetailDto copy = service.duplicateQuestion(20L, manager);

        // Assert
        assertEquals(21L, copy.getQuestionId());
        assertEquals("INACTIVE", copy.getStatus());
        assertEquals("Original", copy.getContent());
    }

    @Test
    @DisplayName("[Normal] updateQuestionStatus - activates INACTIVE question with explanation and archives ACTIVE question")
    void updateQuestionStatus_whenValidTransitions_shouldUpdateStatus() {
        // INACTIVE -> ACTIVE
        Question q = Question.builder()
                .questionId(20L).course(course).questionType("SINGLE_CHOICE").status("INACTIVE")
                .approvalStatus("APPROVED").aiExplanation("Valid explanation").lockVersion(1L).build();
        when(questionRepository.findActiveById(20L)).thenReturn(Optional.of(q));
        when(accessPolicy.canChangeStatus(manager, q)).thenReturn(true);
        when(managerExplanationService.findPendingQuestionIds(List.of(20L))).thenReturn(Set.of());
        when(answerOptionRepository.findByQuestion_QuestionId(20L)).thenReturn(List.of());
        when(questionRepository.save(q)).thenReturn(q);

        QuestionDetailDto activated = service.updateQuestionStatus(20L, new QuestionStatusRequest("ACTIVE", 1L), manager);
        assertEquals("ACTIVE", activated.getStatus());

        // ACTIVE -> ARCHIVED
        when(examQuestionRepository.findByQuestion_QuestionId(20L)).thenReturn(List.of());
        when(examConfigRepository.findPublishedByCourseIds(Set.of(1L))).thenReturn(List.of());
        QuestionDetailDto archived = service.updateQuestionStatus(20L, new QuestionStatusRequest("ARCHIVED", 1L), manager);
        assertEquals("ARCHIVED", archived.getStatus());
    }

    @Test
    @DisplayName("[Abnormal] updateQuestionStatus - rejects lockVersion mismatch, missing explanation, and invalid transitions")
    void updateQuestionStatus_whenInvalidStateOrLockMismatch_shouldThrow() {
        // Lock version mismatch
        Question q = Question.builder().questionId(20L).course(course).status("INACTIVE").lockVersion(2L).build();
        when(questionRepository.findActiveById(20L)).thenReturn(Optional.of(q));
        when(accessPolicy.canChangeStatus(manager, q)).thenReturn(true);
        assertThrows(ResourceConflictException.class,
                () -> service.updateQuestionStatus(20L, new QuestionStatusRequest("ACTIVE", 1L), manager));

        // Missing explanation when activating
        q.setApprovalStatus("APPROVED");
        q.setAiExplanation("  ");
        assertThrows(BadRequestException.class,
                () -> service.updateQuestionStatus(20L, new QuestionStatusRequest("ACTIVE", 2L), manager));

        // ARCHIVED cannot change status
        q.setStatus("ARCHIVED");
        assertThrows(ResourceConflictException.class,
                () -> service.updateQuestionStatus(20L, new QuestionStatusRequest("ACTIVE", 2L), manager));
    }

    @Test
    @DisplayName("[Abnormal] batchUpdateStatus - rejects empty list and missing questions")
    void batchUpdateStatus_whenEmptyOrMissing_shouldThrow() {
        assertThrows(BadRequestException.class,
                () -> service.batchUpdateStatus(new QuestionBatchStatusRequest(List.of(), "ACTIVE"), manager));

        when(questionRepository.findActiveByIdsWithHierarchy(Set.of(99L))).thenReturn(List.of());
        assertThrows(ResourceNotFoundException.class,
                () -> service.batchUpdateStatus(new QuestionBatchStatusRequest(List.of(99L), "ACTIVE"), manager));
    }

    @Test
    @DisplayName("[Normal] codeConfigOf & testCasesOf - returns null for non-CODE questions")
    void codeHelpers_whenNonCodeQuestion_shouldReturnNull() {
        // Arrange
        Question mcq = Question.builder().questionId(1L).questionType("SINGLE_CHOICE").build();

        // Act & Assert
        assertNull(service.codeConfigOf(mcq));
        assertNull(service.testCasesOf(mcq));
    }

    @Test
    @DisplayName("[Normal] updateQuestion - updates content, options, and bumps scoringVersion")
    void updateQuestion_whenValidMcqUpdate_shouldUpdateAndBumpScoringVersion() {
        // Arrange
        com.examprep.entities.Module mod = com.examprep.entities.Module.builder()
                .moduleId(5L).course(course).title("Mod 1").build();
        Question q = Question.builder()
                .questionId(10L).course(course).module(mod).questionType("SINGLE_CHOICE")
                .content("Old question").difficulty("EASY").status("INACTIVE")
                .aiExplanation("Old exp").lockVersion(1L).scoringVersion(1).build();
        AnswerOption oldOpt = AnswerOption.builder().optionId(101L).question(q).optionText("Old A").isCorrect(true).orderIndex(0).build();
        AnswerOption removedOpt = AnswerOption.builder().optionId(102L).question(q).optionText("Old B").isCorrect(false).orderIndex(1).build();

        when(questionRepository.findActiveById(10L)).thenReturn(Optional.of(q));
        when(accessPolicy.canModify(manager, q)).thenReturn(true);
        when(moduleRepository.findById(5L)).thenReturn(Optional.of(mod));
        when(answerOptionRepository.findByQuestion_QuestionId(10L)).thenReturn(List.of(oldOpt, removedOpt));
        when(questionValidator.sanitize(anyString())).thenAnswer(inv -> inv.getArgument(0));
        when(questionRepository.findDuplicateQuestionIds(eq(1L), anyString(), eq(10L), any())).thenReturn(List.of());
        when(answerOptionRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));
        when(questionRepository.save(any(Question.class))).thenAnswer(inv -> inv.getArgument(0));

        QuestionUpdateRequest req = QuestionUpdateRequest.builder()
                .moduleId(5L)
                .lockVersion(1L)
                .content("Updated question")
                .difficulty("MEDIUM")
                .explanation("New explanation")
                .options(List.of(
                        AnswerOptionDto.builder().optionId(101L).optionText("Updated A").isCorrect(true).build(),
                        AnswerOptionDto.builder().optionText("New C").isCorrect(false).build()
                ))
                .build();

        // Act
        QuestionDetailDto res = service.updateQuestion(10L, req, manager);

        // Assert
        assertEquals("Updated question", res.getContent());
        assertEquals("MEDIUM", res.getDifficulty());
        assertEquals(2, q.getScoringVersion());
        assertEquals("MANAGER", q.getAiExplanationSource());
        verify(answerOptionRepository).delete(removedOpt);
    }

    @Test
    @DisplayName("[Abnormal] updateQuestion - rejects lockVersion mismatch, duplicate hash, and type change with attempts")
    void updateQuestion_whenConflictOrInvalidState_shouldThrowResourceConflict() {
        Question q = Question.builder().questionId(10L).course(course).questionType("SINGLE_CHOICE")
                .content("Q").difficulty("EASY").status("ACTIVE").lockVersion(3L).build();
        when(questionRepository.findActiveById(10L)).thenReturn(Optional.of(q));
        when(accessPolicy.canModify(manager, q)).thenReturn(true);

        // Lock version mismatch
        assertThrows(ResourceConflictException.class,
                () -> service.updateQuestion(10L, QuestionUpdateRequest.builder().lockVersion(1L).build(), manager));

        // Changing questionType when attempts exist
        when(attemptAnswerRepository.existsByQuestion_QuestionId(10L)).thenReturn(true);
        assertThrows(ResourceConflictException.class,
                () -> service.updateQuestion(10L, QuestionUpdateRequest.builder().questionType("ESSAY").build(), manager));

        // Duplicate content hash
        when(questionValidator.sanitize(any())).thenAnswer(inv -> inv.getArgument(0));
        when(answerOptionRepository.findByQuestion_QuestionId(10L)).thenReturn(List.of());
        when(questionRepository.findDuplicateQuestionIds(eq(1L), anyString(), eq(10L), any())).thenReturn(List.of(99L));
        assertThrows(ResourceConflictException.class,
                () -> service.updateQuestion(10L, QuestionUpdateRequest.builder().content("Dup").build(), manager));
    }

    @Test
    @DisplayName("[Normal] updateQuestion - updates ORDERING options and CODE config/testCases")
    void updateQuestion_whenOrderingAndCode_shouldSaveAnswerKeyAndCodeConfig() {
        // ORDERING
        Question ord = Question.builder().questionId(20L).course(course).questionType("ORDERING")
                .content("Order steps").difficulty("MEDIUM").status("INACTIVE")
                .answerKey("{\"correctOrder\":[201,202]}").lockVersion(1L).scoringVersion(1).build();
        AnswerOption o1 = AnswerOption.builder().optionId(201L).question(ord).optionText("Step 1").orderIndex(0).build();
        AnswerOption o2 = AnswerOption.builder().optionId(202L).question(ord).optionText("Step 2").orderIndex(1).build();
        when(questionRepository.findActiveById(20L)).thenReturn(Optional.of(ord));
        when(accessPolicy.canModify(manager, ord)).thenReturn(true);
        when(answerOptionRepository.findByQuestion_QuestionId(20L)).thenReturn(List.of(o1, o2));
        when(questionValidator.sanitize(any())).thenAnswer(inv -> inv.getArgument(0));
        when(questionRepository.findDuplicateQuestionIds(eq(1L), anyString(), eq(20L), any())).thenReturn(List.of());
        when(answerOptionRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));
        when(questionRepository.save(any(Question.class))).thenAnswer(inv -> inv.getArgument(0));

        QuestionUpdateRequest ordReq = QuestionUpdateRequest.builder()
                .options(List.of(
                        AnswerOptionDto.builder().optionId(201L).optionText("Step 1").key("k1").build(),
                        AnswerOptionDto.builder().optionId(202L).optionText("Step 2").key("k2").build()
                ))
                .answerKey(Map.of("correctOrder", List.of("k2", "k1")))
                .build();
        QuestionDetailDto ordRes = service.updateQuestion(20L, ordReq, manager);
        assertEquals(2, ord.getScoringVersion());
        assertNotNull(ordRes);

        // CODE
        Question codeQ = Question.builder().questionId(30L).course(course).questionType("CODE")
                .content("Sum two").difficulty("EASY").status("INACTIVE").lockVersion(1L).scoringVersion(1).build();
        when(questionRepository.findActiveById(30L)).thenReturn(Optional.of(codeQ));
        when(accessPolicy.canModify(manager, codeQ)).thenReturn(true);
        when(answerOptionRepository.findByQuestion_QuestionId(30L)).thenReturn(List.of());
        when(codeQuestionConfigRepository.findById(30L)).thenReturn(Optional.empty());
        when(codeTestCaseRepository.findByQuestionQuestionIdOrderByOrderIndexAscTestCaseIdAsc(30L)).thenReturn(List.of());

        QuestionUpdateRequest codeReq = QuestionUpdateRequest.builder()
                .codeConfig(CodeConfigDto.builder().allowedLanguages(List.of("java")).codeTemplate("class Main{}").timeLimitMs(3000).memoryLimitKb(131072).build())
                .testCases(List.of(TestCaseDto.builder().inputData("1 2").expectedOutput("3").hidden(false).build()))
                .build();
        QuestionDetailDto codeRes = service.updateQuestion(30L, codeReq, manager);
        assertEquals(2, codeQ.getScoringVersion());
        verify(codeQuestionConfigRepository).save(any(CodeQuestionConfig.class));
        verify(codeTestCaseRepository).saveAll(anyList());
        assertNotNull(codeRes);
    }

    @Test
    @DisplayName("[Normal] createGroupWithQuestions & publishGroupQuestions - creates group, questions, and publishes drafts")
    void createAndPublishGroupQuestions_whenValid_shouldSucceed() {
        // Arrange
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(questionGroupRepository.saveAndFlush(any(QuestionGroup.class))).thenAnswer(inv -> {
            QuestionGroup g = inv.getArgument(0);
            g.setGroupId(77L);
            return g;
        });
        QuestionGroup savedGroup = QuestionGroup.builder()
                .groupId(77L).course(course).questionType("QUIZ").title("Reading").passageText("Passage").build();
        when(questionGroupRepository.findById(77L)).thenReturn(Optional.of(savedGroup));
        when(questionValidator.sanitize(any())).thenAnswer(inv -> inv.getArgument(0));
        when(questionRepository.findExistingContentHashes(eq(1L), anySet())).thenReturn(Set.of());
        when(questionRepository.saveAll(anyList())).thenAnswer(inv -> {
            List<Question> qs = inv.getArgument(0);
            for (int i = 0; i < qs.size(); i++) qs.get(i).setQuestionId(500L + i);
            return qs;
        });

        QuestionCreateRequest item = QuestionCreateRequest.builder()
                .questionType("SINGLE_CHOICE").content("Q1").difficulty("EASY")
                .options(List.of(
                        AnswerOptionDto.builder().optionText("A").isCorrect(true).build(),
                        AnswerOptionDto.builder().optionText("B").isCorrect(false).build()
                )).build();
        QuestionGroupBatchCreateRequest batchReq = QuestionGroupBatchCreateRequest.builder()
                .courseId(1L).questionType("QUIZ").title("Reading").passageText("Passage")
                .questions(List.of(item)).build();

        // Act
        QuestionGroupBatchCreateResponse created = service.createGroupWithQuestions(batchReq, manager);

        // Assert create
        assertEquals(77L, created.getGroup().getGroupId());
        assertEquals(1, created.getQuestions().size());

        // Arrange publish
        Question draftQ = Question.builder().questionId(500L).course(course).group(savedGroup)
                .questionType("SINGLE_CHOICE").content("Q1").difficulty("EASY")
                .status("INACTIVE").approvalStatus("APPROVED").aiExplanation("Exp").build();
        when(questionRepository.findByGroupGroupIdOrderByQuestionIdAsc(77L)).thenReturn(List.of(draftQ));
        when(questionRepository.findActiveByIdsWithHierarchy(Set.of(500L))).thenReturn(List.of(draftQ));
        when(accessPolicy.canChangeStatus(manager, draftQ)).thenReturn(true);
        when(answerOptionRepository.findByQuestionIds(Set.of(500L))).thenReturn(List.of());
        when(managerExplanationService.findPendingQuestionIds(Set.of(500L))).thenReturn(Set.of());
        when(questionRepository.saveAll(anyList())).thenReturn(List.of(draftQ));

        // Act publish
        QuestionGroupResponse pubRes = service.publishGroupQuestions(77L, manager);

        // Assert publish
        assertEquals(1L, pubRes.getPublishedQuestionCount());
        assertEquals(0L, pubRes.getDraftQuestionCount());
    }

    @Test
    @DisplayName("[Abnormal] createGroupWithQuestions & publishGroupQuestions - rejects empty/unauthorized/missing")
    void createAndPublishGroupQuestions_whenInvalid_shouldThrow() {
        assertThrows(BadRequestException.class,
                () -> service.createGroupWithQuestions(QuestionGroupBatchCreateRequest.builder().build(), manager));
        assertThrows(BadRequestException.class,
                () -> service.createGroupWithQuestions(QuestionGroupBatchCreateRequest.builder()
                        .courseId(null).questions(List.of(new QuestionCreateRequest())).build(), manager));

        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        assertThrows(ForbiddenException.class,
                () -> service.createGroupWithQuestions(QuestionGroupBatchCreateRequest.builder()
                        .courseId(1L).questionType("QUIZ").title("T").passageText("P")
                        .questions(List.of(new QuestionCreateRequest())).build(), student));

        when(questionGroupRepository.findById(88L)).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class, () -> service.publishGroupQuestions(88L, manager));
    }

    @Test
    @DisplayName("[Normal] getQuestions - lists paged questions when manager has courses")
    void getQuestions_whenManagerHasCourses_shouldReturnMappedPage() {
        // Arrange
        Question q = Question.builder().questionId(11L).course(course).questionType("SINGLE_CHOICE")
                .content("What is OOP?").difficulty("EASY").status("ACTIVE").build();
        when(courseRepository.findCourseIdsManagedByUser(10L)).thenReturn(List.of(1L));
        when(questionRepository.findAll(any(Specification.class), any(PageRequest.class)))
                .thenReturn(new PageImpl<>(List.of(q)));
        when(answerOptionRepository.findByQuestionIds(List.of(11L))).thenReturn(List.of());

        // Act
        Page<QuestionListItemDto> page = service.getQuestions(
                1L, null, null, null, "SINGLE_CHOICE", null, "EASY", "ACTIVE",
                null, null, null, null, "OOP", null,
                PageRequest.of(0, 10), UserPrincipal.create(manager));

        // Assert
        assertEquals(1, page.getTotalElements());
        assertEquals("What is OOP?", page.getContent().get(0).getContent());
    }

    @Test
    @DisplayName("[Normal] duplicateQuestion - clones ORDERING question and remaps correctOrder option IDs")
    void duplicateQuestion_whenOrderingWithOptions_shouldCloneAndRemapCorrectOrder() {
        Question original = Question.builder()
                .questionId(10L).course(course).createdBy(manager)
                .questionType("ORDERING").difficulty("MEDIUM").content("Order steps")
                .answerKey("{\"correctOrder\":[101,102]}")
                .status("ACTIVE").approvalStatus("APPROVED").aiExplanation("Exp").build();
        AnswerOption o1 = AnswerOption.builder().optionId(101L).question(original).optionText("Step 1").orderIndex(1).build();
        AnswerOption o2 = AnswerOption.builder().optionId(102L).question(original).optionText("Step 2").orderIndex(2).build();

        when(questionRepository.findActiveById(10L)).thenReturn(Optional.of(original));
        when(accessPolicy.canView(manager, original)).thenReturn(true);
        when(questionRepository.save(any(Question.class))).thenAnswer(inv -> {
            Question q = inv.getArgument(0);
            if (q.getQuestionId() == null) q.setQuestionId(20L);
            return q;
        });
        when(answerOptionRepository.findByQuestion_QuestionId(10L)).thenReturn(List.of(o1, o2));
        when(answerOptionRepository.saveAll(anyList())).thenAnswer(inv -> {
            List<AnswerOption> list = inv.getArgument(0);
            list.get(0).setOptionId(201L);
            list.get(1).setOptionId(202L);
            return list;
        });
        when(answerOptionRepository.findByQuestion_QuestionId(20L)).thenReturn(List.of(
                AnswerOption.builder().optionId(201L).optionText("Step 1").orderIndex(1).build(),
                AnswerOption.builder().optionId(202L).optionText("Step 2").orderIndex(2).build()
        ));

        QuestionDetailDto dto = service.duplicateQuestion(10L, manager);
        assertEquals(20L, dto.getQuestionId());
        assertEquals("INACTIVE", dto.getStatus());
        assertTrue(dto.getAnswerKey().toString().contains("201"));
        assertTrue(dto.getAnswerKey().toString().contains("202"));
    }

    @Test
    @DisplayName("[Abnormal] deleteQuestion - throws ResourceConflictException when question is in a published exam")
    void deleteQuestion_whenInPublishedExam_shouldThrowConflict() {
        Question q = Question.builder().questionId(10L).course(course).createdBy(manager)
                .questionType("SINGLE_CHOICE").status("ACTIVE").approvalStatus("APPROVED").build();
        Exam pubExam = Exam.builder().examId(99L).status("PUBLISHED").build();
        ExamQuestion link = ExamQuestion.builder().exam(pubExam).question(q).build();

        when(questionRepository.findActiveById(10L)).thenReturn(Optional.of(q));
        when(accessPolicy.canModify(manager, q)).thenReturn(true);
        when(examQuestionRepository.findByQuestion_QuestionId(10L)).thenReturn(List.of(link));

        assertThrows(ResourceConflictException.class, () -> service.deleteQuestion(10L, manager));
    }

    @Test
    @DisplayName("[Normal] batchUpdateStatus - updates multiple INACTIVE questions to ACTIVE")
    void batchUpdateStatus_whenOwned_shouldUpdateAll() {
        Question q1 = Question.builder().questionId(10L).course(course).createdBy(manager)
                .questionType("SINGLE_CHOICE").status("INACTIVE").approvalStatus("APPROVED").aiExplanation("Exp 1").build();
        Question q2 = Question.builder().questionId(11L).course(course).createdBy(manager)
                .questionType("SINGLE_CHOICE").status("INACTIVE").approvalStatus("APPROVED").aiExplanation("Exp 2").build();
        when(questionRepository.findActiveByIdsWithHierarchy(anyCollection())).thenReturn(List.of(q1, q2));
        lenient().when(accessPolicy.canChangeStatus(manager, q1)).thenReturn(true);
        lenient().when(accessPolicy.canChangeStatus(manager, q2)).thenReturn(true);

        var res = service.batchUpdateStatus(
                com.examprep.dto.question.QuestionBatchStatusRequest.builder()
                        .questionIds(List.of(10L, 11L)).status("ACTIVE").build(),
                manager);
        assertEquals(2, res.size());
        assertEquals("ACTIVE", q1.getStatus());
        assertEquals("ACTIVE", q2.getStatus());
    }

    @Test
    @DisplayName("[Normal] createQuestionsBatch - creates ESSAY with rubric, FILL_BLANK, and CODE questions")
    void createQuestionsBatch_whenEssayFillBlankAndCode_shouldSanitizeAndSave() {
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(questionValidator.sanitize(any())).thenAnswer(inv -> inv.getArgument(0));
        when(questionRepository.findExistingContentHashes(eq(1L), anySet())).thenReturn(Set.of());
        when(questionRepository.saveAll(anyList())).thenAnswer(inv -> {
            List<Question> list = inv.getArgument(0);
            long id = 100L;
            for (Question q : list) q.setQuestionId(id++);
            return list;
        });

        QuestionCreateRequest essay = QuestionCreateRequest.builder()
                .questionType("ESSAY").difficulty("MEDIUM").content("Explain OOP")
                .essayGradingRubric(Map.of("maxWords", 200, "criteria", List.of(Map.of("name", "Clarity", "weight", 1))))
                .build();
        QuestionCreateRequest fill = QuestionCreateRequest.builder()
                .questionType("FILL_BLANK").difficulty("EASY").content("Java runs on {{1}}")
                .answerKey(Map.of("blanks", List.of(Map.of("index", 1, "accepted", List.of("JVM")))))
                .build();
        QuestionCreateRequest code = QuestionCreateRequest.builder()
                .questionType("CODE").difficulty("HARD").content("Add two numbers")
                .codeConfig(com.examprep.dto.question.CodeConfigDto.builder()
                        .allowedLanguages(List.of("PYTHON")).timeLimitMs(2000).memoryLimitKb(65536).build())
                .testCases(List.of(com.examprep.dto.question.TestCaseDto.builder()
                        .inputData("1 2").expectedOutput("3").hidden(false).orderIndex(0).build()))
                .build();

        List<QuestionDetailDto> created = service.createQuestionsBatch(1L, null, List.of(essay, fill, code), manager);
        assertEquals(3, created.size());
        verify(codeQuestionConfigRepository, times(1)).save(any());
        verify(codeTestCaseRepository, times(1)).saveAll(anyList());
    }

    @Test
    @DisplayName("[Normal] updateQuestion - updates ESSAY rubric and FILL_BLANK answerKey with version bump")
    void updateQuestion_whenEssayAndFillBlank_shouldSanitizeAndBumpVersion() {
        Question essayQ = Question.builder().questionId(40L).course(course).createdBy(manager)
                .questionType("ESSAY").difficulty("MEDIUM").content("Old essay")
                .essayGradingRubric("{\"maxWords\":100,\"criteria\":[{\"name\":\"A\",\"weight\":1}]}")
                .status("INACTIVE").approvalStatus("APPROVED").scoringVersion(1).lockVersion(1L).build();
        when(questionRepository.findActiveById(40L)).thenReturn(Optional.of(essayQ));
        when(accessPolicy.canModify(manager, essayQ)).thenReturn(true);
        when(questionValidator.sanitize(any())).thenAnswer(inv -> inv.getArgument(0));
        when(questionRepository.save(any(Question.class))).thenAnswer(inv -> inv.getArgument(0));

        QuestionUpdateRequest essayReq = QuestionUpdateRequest.builder()
                .content("New essay").difficulty("HARD")
                .essayGradingRubric(Map.of("maxWords", 250, "criteria", List.of(Map.of("name", "Depth", "weight", 2))))
                .build();
        QuestionDetailDto essayDto = service.updateQuestion(40L, essayReq, manager);
        assertEquals(2, essayQ.getScoringVersion());
        assertNotNull(essayDto);

        Question fillQ = Question.builder().questionId(41L).course(course).createdBy(manager)
                .questionType("FILL_BLANK").difficulty("EASY").content("Java runs on {{1}}")
                .answerKey("{\"blanks\":[{\"index\":1,\"accepted\":[\"JVM\"]}]}")
                .status("INACTIVE").approvalStatus("APPROVED").scoringVersion(1).lockVersion(1L).build();
        when(questionRepository.findActiveById(41L)).thenReturn(Optional.of(fillQ));
        when(accessPolicy.canModify(manager, fillQ)).thenReturn(true);
        QuestionUpdateRequest fillReq = QuestionUpdateRequest.builder()
                .answerKey(Map.of("blanks", List.of(Map.of("index", 1, "accepted", List.of("JVM", "JRE")))))
                .build();
        service.updateQuestion(41L, fillReq, manager);
        assertEquals(2, fillQ.getScoringVersion());
    }

    @Test
    @DisplayName("[Normal] duplicateQuestion - clones CODE question including CodeQuestionConfig and testCases")
    void duplicateQuestion_whenCodeQuestion_shouldCopyConfigAndTestCases() {
        Question codeQ = Question.builder()
                .questionId(30L).course(course).createdBy(manager)
                .questionType("CODE").difficulty("HARD").content("Solve sum")
                .status("ACTIVE").approvalStatus("APPROVED").aiExplanation("Exp").build();
        CodeQuestionConfig cfg = CodeQuestionConfig.builder().questionId(30L).allowedLanguages("[\"PYTHON\"]")
                .codeTemplate("def solve(): pass").timeLimitMs(3000).memoryLimitKb(65536).build();
        CodeTestCase tc = CodeTestCase.builder().testCaseId(1L).question(codeQ).inputData("1 2").expectedOutput("3")
                .hidden(false).orderIndex(0).build();

        when(questionRepository.findActiveById(30L)).thenReturn(Optional.of(codeQ));
        when(accessPolicy.canView(manager, codeQ)).thenReturn(true);
        when(questionRepository.save(any(Question.class))).thenAnswer(inv -> {
            Question q = inv.getArgument(0);
            if (q.getQuestionId() == null) q.setQuestionId(31L);
            return q;
        });
        when(answerOptionRepository.findByQuestion_QuestionId(30L)).thenReturn(List.of());
        when(codeQuestionConfigRepository.findById(30L)).thenReturn(Optional.of(cfg));
        when(codeTestCaseRepository.findByQuestionQuestionIdOrderByOrderIndexAscTestCaseIdAsc(30L)).thenReturn(List.of(tc));

        QuestionDetailDto dto = service.duplicateQuestion(30L, manager);
        assertEquals(31L, dto.getQuestionId());
        verify(codeQuestionConfigRepository).save(any(CodeQuestionConfig.class));
        verify(codeTestCaseRepository).saveAll(anyList());
    }

    @Test
    @DisplayName("[Normal] getQuestions - filters by course, module, group, types, search and invokes Specification")
    @SuppressWarnings("unchecked")
    void getQuestions_whenFiltersProvided_shouldBuildSpecificationAndReturnPage() {
        QuestionGroup grp = QuestionGroup.builder().groupId(30L).course(course).title("Reading").questionType("QUIZ").build();
        com.examprep.entities.Module mod = com.examprep.entities.Module.builder().moduleId(10L).course(course).title("M1").build();
        Question qItem = Question.builder()
                .questionId(11L).course(course).module(mod).group(grp).createdBy(manager)
                .questionType("SINGLE_CHOICE").difficulty("EASY").content("What is Java?")
                .status("ACTIVE").approvalStatus("APPROVED").creatorRole("COURSE_MANAGER").source("MANUAL")
                .aiExplanation("OOP lang").build();
        when(courseRepository.findCourseIdsManagedByUser(manager.getUserId())).thenReturn(List.of(1L));
        when(moduleRepository.findCourseId(10L)).thenReturn(Optional.of(1L));
        when(questionGroupRepository.findById(30L)).thenReturn(Optional.of(grp));
        when(questionRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(qItem)));
        when(managerExplanationService.resolveExplanationStatuses(anyList())).thenReturn(Map.of(11L, "READY"));

        org.mockito.ArgumentCaptor<org.springframework.data.jpa.domain.Specification<Question>> specCap =
                org.mockito.ArgumentCaptor.forClass(org.springframework.data.jpa.domain.Specification.class);

        var page = service.getQuestions(1L, 10L, 30L, "QUIZ", "SINGLE_CHOICE",
                List.of("SINGLE_CHOICE"), "EASY", "ACTIVE", "APPROVED", "COURSE_MANAGER",
                "MANUAL", manager.getUserId(), "java", List.of(11L),
                org.springframework.data.domain.PageRequest.of(0, 10), UserPrincipal.create(manager));
        assertEquals(1, page.getTotalElements());
        assertEquals(11L, page.getContent().get(0).getQuestionId());

        verify(questionRepository).findAll(specCap.capture(), any(org.springframework.data.domain.Pageable.class));
        jakarta.persistence.criteria.Root<Question> root = mock(jakarta.persistence.criteria.Root.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        jakarta.persistence.criteria.CriteriaQuery<?> q = mock(jakarta.persistence.criteria.CriteriaQuery.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        jakarta.persistence.criteria.CriteriaBuilder cb = mock(jakarta.persistence.criteria.CriteriaBuilder.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        when(cb.lower(any())).thenReturn(mock(jakarta.persistence.criteria.Expression.class));
        when(cb.and(any(jakarta.persistence.criteria.Predicate.class), any(jakarta.persistence.criteria.Predicate.class)))
                .thenReturn(mock(jakarta.persistence.criteria.Predicate.class));
        assertNotNull(specCap.getValue().toPredicate(root, q, cb));
    }

    @Test
    @DisplayName("[Abnormal] deleteQuestion - throws conflict when archiving shrinks published RANDOM exam pool below required")
    void deleteQuestion_whenImpactsPublishedRandomConfig_shouldThrow() {
        QuestionGroup grp = QuestionGroup.builder().groupId(30L).course(course).build();
        Question q = Question.builder()
                .questionId(30L).course(course).group(grp).createdBy(manager)
                .questionType("SINGLE_CHOICE").difficulty("EASY").content("Q30")
                .status("ACTIVE").approvalStatus("APPROVED").build();
        Exam pubExam = Exam.builder().examId(5L).course(course).title("Pub").status("PUBLISHED").build();
        com.examprep.entities.ExamConfig rule = com.examprep.entities.ExamConfig.builder().exam(pubExam).questionType("SINGLE_CHOICE").difficulty("EASY").numberOfQuestions(1).build();

        when(questionRepository.findActiveById(30L)).thenReturn(Optional.of(q));
        when(accessPolicy.canModify(manager, q)).thenReturn(true);
        when(examQuestionRepository.findByQuestion_QuestionId(30L)).thenReturn(List.of());
        when(examGroupRepository.findPublishedExamsByGroupId(30L)).thenReturn(List.of(pubExam));
        when(examConfigRepository.findPublishedByCourseIds(anyCollection())).thenReturn(List.of(rule));
        when(questionRepository.findDrawableIds(1L, null, "SINGLE_CHOICE", "EASY")).thenReturn(List.of(30L));
        when(examQuestionRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());
        when(examGroupRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());

        assertThrows(com.examprep.exceptions.BaseException.class, () -> service.deleteQuestion(30L, manager));
    }

    private QuestionServiceImpl serviceWithRealValidator() {
        return new QuestionServiceImpl(
                questionRepository, answerOptionRepository, courseRepository, moduleRepository,
                questionGroupRepository, courseManagerRepository, examQuestionRepository,
                examGroupRepository, examConfigRepository, entityManager, attemptAnswerRepository,
                documentRepository, userSubscriptionRepository, aiUsageLogRepository,
                aiClient, accessPolicy, new QuestionValidator(objectMapper), objectMapper,
                codeQuestionConfigRepository, codeTestCaseRepository, managerExplanationService
        );
    }

    private void stubBatchCreateAccess() {
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(courseManagerRepository.existsByCourse_CourseIdAndUser_UserId(1L, 10L)).thenReturn(true);
    }

    @Test
    @DisplayName("[Abnormal] createQuestionsBatch - rejects SINGLE_CHOICE with only one answer option (DEF-065)")
    void createQuestionsBatch_whenSingleChoiceHasOneOption_shouldThrowValidationError() {
        stubBatchCreateAccess();
        QuestionCreateRequest req = QuestionCreateRequest.builder()
                .questionType("SINGLE_CHOICE").difficulty("EASY").content("What is 1+1?")
                .options(List.of(AnswerOptionDto.builder().optionText("2").isCorrect(true).build()))
                .build();
        assertThrows(com.examprep.exceptions.QuestionValidationException.class,
                () -> serviceWithRealValidator().createQuestionsBatch(1L, null, List.of(req), manager));
    }

    @Test
    @DisplayName("[Abnormal] createQuestionsBatch - rejects SINGLE_CHOICE with multiple correct options")
    void createQuestionsBatch_whenSingleChoiceHasMultipleCorrectOptions_shouldThrowValidationError() {
        stubBatchCreateAccess();
        QuestionCreateRequest req = QuestionCreateRequest.builder()
                .questionType("SINGLE_CHOICE").difficulty("EASY").content("Pick one")
                .options(List.of(
                        AnswerOptionDto.builder().optionText("A").isCorrect(true).build(),
                        AnswerOptionDto.builder().optionText("B").isCorrect(true).build()))
                .build();
        assertThrows(com.examprep.exceptions.QuestionValidationException.class,
                () -> serviceWithRealValidator().createQuestionsBatch(1L, null, List.of(req), manager));
    }

    @Test
    @DisplayName("[Abnormal] createQuestionsBatch - rejects MULTIPLE_CHOICE with zero correct options")
    void createQuestionsBatch_whenMultipleChoiceHasNoCorrectOption_shouldThrowValidationError() {
        stubBatchCreateAccess();
        QuestionCreateRequest req = QuestionCreateRequest.builder()
                .questionType("MULTIPLE_CHOICE").difficulty("MEDIUM").content("Select all")
                .options(List.of(
                        AnswerOptionDto.builder().optionText("A").isCorrect(false).build(),
                        AnswerOptionDto.builder().optionText("B").isCorrect(false).build()))
                .build();
        assertThrows(com.examprep.exceptions.QuestionValidationException.class,
                () -> serviceWithRealValidator().createQuestionsBatch(1L, null, List.of(req), manager));
    }

    @Test
    @DisplayName("[Abnormal] createQuestionsBatch - rejects FILL_BLANK missing blanks metadata or placeholder")
    void createQuestionsBatch_whenFillBlankMissingBlanksOrPlaceholder_shouldThrowValidationError() {
        stubBatchCreateAccess();
        QuestionCreateRequest req = QuestionCreateRequest.builder()
                .questionType("FILL_BLANK").difficulty("EASY").content("Java runs on JVM")
                .answerKey(Map.of("blanks", List.of()))
                .build();
        assertThrows(com.examprep.exceptions.QuestionValidationException.class,
                () -> serviceWithRealValidator().createQuestionsBatch(1L, null, List.of(req), manager));
    }

    @Test
    @DisplayName("[Abnormal] createQuestionsBatch - rejects MATCHING with fewer than two pairs")
    void createQuestionsBatch_whenMatchingHasLessThanTwoPairs_shouldThrowValidationError() {
        stubBatchCreateAccess();
        QuestionCreateRequest req = QuestionCreateRequest.builder()
                .questionType("MATCHING").difficulty("MEDIUM").content("Match pairs")
                .answerKey(Map.of("pairs", List.of(Map.of("left", "JVM", "right", "Runtime"))))
                .build();
        assertThrows(com.examprep.exceptions.QuestionValidationException.class,
                () -> serviceWithRealValidator().createQuestionsBatch(1L, null, List.of(req), manager));
    }

    @Test
    @DisplayName("[Abnormal] createQuestionsBatch - rejects ORDERING missing correctOrder answerKey")
    void createQuestionsBatch_whenOrderingMissingCorrectOrder_shouldThrowValidationError() {
        stubBatchCreateAccess();
        QuestionCreateRequest req = QuestionCreateRequest.builder()
                .questionType("ORDERING").difficulty("MEDIUM").content("Order steps")
                .options(List.of(
                        AnswerOptionDto.builder().optionText("Step 1").build(),
                        AnswerOptionDto.builder().optionText("Step 2").build()))
                .answerKey(Map.of())
                .build();
        assertThrows(com.examprep.exceptions.QuestionValidationException.class,
                () -> serviceWithRealValidator().createQuestionsBatch(1L, null, List.of(req), manager));
    }

    @Test
    @DisplayName("[Abnormal] createQuestionsBatch - rejects ESSAY when minWords exceeds maxWords (DEF-095)")
    void createQuestionsBatch_whenEssayHasInvalidMinMaxWords_shouldThrowValidationError() {
        stubBatchCreateAccess();
        QuestionCreateRequest req = QuestionCreateRequest.builder()
                .questionType("ESSAY").difficulty("HARD").content("Explain SOLID")
                .questionMetadata(Map.of("minWords", 500, "maxWords", 100))
                .build();
        assertThrows(com.examprep.exceptions.QuestionValidationException.class,
                () -> serviceWithRealValidator().createQuestionsBatch(1L, null, List.of(req), manager));
    }

    @Test
    @DisplayName("[Abnormal] createQuestionsBatch - rejects CODE missing starter code or test cases (DEF-073)")
    void createQuestionsBatch_whenCodeMissingStarterCodeOrTestCases_shouldThrowValidationError() {
        stubBatchCreateAccess();
        QuestionCreateRequest req = QuestionCreateRequest.builder()
                .questionType("CODE").difficulty("HARD").content("Solve two sum")
                .codeConfig(CodeConfigDto.builder().allowedLanguages(List.of("JAVA")).codeTemplate("").build())
                .testCases(List.of())
                .build();
        assertThrows(com.examprep.exceptions.QuestionValidationException.class,
                () -> serviceWithRealValidator().createQuestionsBatch(1L, null, List.of(req), manager));
    }

    @Test
    @DisplayName("[Abnormal] createQuestionsBatch - rejects DIAGRAM missing diagramMetadata (DEF-052)")
    void createQuestionsBatch_whenDiagramMissingMetadata_shouldThrowValidationError() {
        stubBatchCreateAccess();
        QuestionCreateRequest req = QuestionCreateRequest.builder()
                .questionType("DIAGRAM").difficulty("MEDIUM").content("Draw ERD")
                .build();
        assertThrows(com.examprep.exceptions.QuestionValidationException.class,
                () -> serviceWithRealValidator().createQuestionsBatch(1L, null, List.of(req), manager));
    }

    @Test
    @DisplayName("[Abnormal] createQuestionsBatch - rejects unsupported questionType and invalid difficulty")
    void createQuestionsBatch_whenUnknownTypeOrInvalidDifficulty_shouldThrowValidationError() {
        stubBatchCreateAccess();
        QuestionCreateRequest req = QuestionCreateRequest.builder()
                .questionType("UNSUPPORTED_TYPE").difficulty("IMPOSSIBLE").content("Bad question")
                .build();
        assertThrows(com.examprep.exceptions.QuestionValidationException.class,
                () -> serviceWithRealValidator().createQuestionsBatch(1L, null, List.of(req), manager));
    }

    @Test
    @DisplayName("[Normal] updateQuestion - clears module when moduleId is explicit null and preserves when omitted")
    void updateQuestion_moduleIdNullVsOmitted_shouldClearOnlyWhenPresent() throws Exception {
        com.examprep.entities.Module mod = com.examprep.entities.Module.builder()
                .moduleId(5L).course(course).title("Mod 1").build();
        Question q = Question.builder()
                .questionId(10L).course(course).module(mod).questionType("SINGLE_CHOICE")
                .content("Original Q").difficulty("EASY").status("INACTIVE")
                .lockVersion(1L).scoringVersion(1).build();
        AnswerOption opt1 = AnswerOption.builder().optionId(101L).question(q).optionText("A").isCorrect(true).orderIndex(0).build();
        AnswerOption opt2 = AnswerOption.builder().optionId(102L).question(q).optionText("B").isCorrect(false).orderIndex(1).build();

        when(questionRepository.findActiveById(10L)).thenReturn(Optional.of(q));
        when(accessPolicy.canModify(manager, q)).thenReturn(true);
        when(answerOptionRepository.findByQuestion_QuestionId(10L)).thenReturn(List.of(opt1, opt2));
        when(questionValidator.sanitize(anyString())).thenAnswer(inv -> inv.getArgument(0));
        when(questionRepository.findDuplicateQuestionIds(eq(1L), anyString(), eq(10L), any())).thenReturn(List.of());
        when(questionRepository.save(any(Question.class))).thenAnswer(inv -> inv.getArgument(0));

        // 1) Omitting moduleId keeps the existing module
        QuestionUpdateRequest omitted = QuestionUpdateRequest.builder()
                .lockVersion(1L)
                .content("Keep module Q")
                .build();
        assertFalse(omitted.isModuleIdPresent());
        service.updateQuestion(10L, omitted, manager);
        assertSame(mod, q.getModule());

        // 2) JSON explicit "moduleId": null clears the module back to General
        QuestionUpdateRequest jsonNull = new com.fasterxml.jackson.databind.ObjectMapper()
                .readValue("{\"moduleId\":null,\"lockVersion\":1,\"content\":\"Move to general\"}",
                        QuestionUpdateRequest.class);
        assertTrue(jsonNull.isModuleIdPresent());
        service.updateQuestion(10L, jsonNull, manager);
        assertNull(q.getModule());

        // 3) Re-attach module, then verify builder .moduleId(null) also clears it
        q.setModule(mod);
        QuestionUpdateRequest builderNull = QuestionUpdateRequest.builder()
                .moduleId(null)
                .lockVersion(1L)
                .content("Move to general via builder")
                .build();
        assertTrue(builderNull.isModuleIdPresent());
        service.updateQuestion(10L, builderNull, manager);
        assertNull(q.getModule());
    }
}
