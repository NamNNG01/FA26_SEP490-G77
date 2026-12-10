package com.examprep.services;

import com.examprep.dto.ExamRequests;
import com.examprep.dto.ExamResponse;
import com.examprep.dto.PageResponse;
import com.examprep.dto.question.QuestionCreateRequest;
import com.examprep.dto.question.QuestionDetailDto;
import com.examprep.entities.Course;
import com.examprep.entities.Exam;
import com.examprep.entities.ExamGroup;
import com.examprep.entities.ExamQuestion;
import com.examprep.entities.Question;
import com.examprep.entities.QuestionGroup;
import com.examprep.entities.User;
import com.examprep.exceptions.BadRequestException;
import com.examprep.exceptions.ResourceConflictException;
import com.examprep.exceptions.ResourceNotFoundException;
import com.examprep.dto.question.ImportBlockResult;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.mock.web.MockMultipartFile;
import com.examprep.repositories.AttemptAnswerRepository;
import com.examprep.repositories.CourseManagerRepository;
import com.examprep.repositories.CourseRepository;
import com.examprep.repositories.ExamAttemptRepository;
import com.examprep.repositories.ExamConfigRepository;
import com.examprep.repositories.ExamGroupRepository;
import com.examprep.repositories.ExamQuestionRepository;
import com.examprep.repositories.ExamRepository;
import com.examprep.repositories.ModuleRepository;
import com.examprep.repositories.QuestionGroupRepository;
import com.examprep.repositories.QuestionRepository;
import com.examprep.repositories.UserRepository;
import com.examprep.security.UserPrincipal;
import com.examprep.util.importer.DocxTextExtractor;
import com.examprep.util.importer.ExcelQuestionParser;
import com.examprep.util.importer.PdfTextExtractor;
import com.examprep.util.importer.TemplateBlockParser;
import com.examprep.util.importer.TemplateQuestionMapper;
import com.examprep.util.validation.QuestionValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ManagerExamServiceTest {

    @Mock private ExamRepository examRepository;
    @Mock private ExamQuestionRepository linkRepository;
    @Mock private ExamGroupRepository groupLinkRepository;
    @Mock private ExamConfigRepository configRepository;
    @Mock private ExamAttemptRepository attemptRepository;
    @Mock private AttemptAnswerRepository attemptAnswerRepository;
    @Mock private QuestionRepository questionRepository;
    @Mock private QuestionGroupRepository groupRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private CourseManagerRepository assignmentRepository;
    @Mock private ModuleRepository moduleRepository;
    @Mock private UserRepository userRepository;
    @Mock private QuestionService questionService;
    @Mock private QuestionValidator questionValidator;
    @Mock private PdfTextExtractor pdfTextExtractor;
    @Mock private DocxTextExtractor docxTextExtractor;
    @Mock private ExcelQuestionParser excelQuestionParser;
    @Mock private TemplateBlockParser templateBlockParser;
    @Mock private TemplateQuestionMapper templateQuestionMapper;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private ManagerExamServiceImpl service;
    private UserPrincipal manager;
    private Course course;

    @BeforeEach
    void setUp() {
        service = new ManagerExamServiceImpl(
                examRepository, linkRepository, groupLinkRepository, configRepository,
                attemptRepository, attemptAnswerRepository, questionRepository, groupRepository,
                courseRepository, assignmentRepository, moduleRepository, userRepository,
                objectMapper, questionService, questionValidator, pdfTextExtractor,
                docxTextExtractor, excelQuestionParser, templateBlockParser, templateQuestionMapper
        );
        manager = UserPrincipal.builder().id(10L).role(User.ROLE_COURSE_MANAGER).build();
        User owner = User.builder().userId(10L).fullName("Manager").build();
        course = Course.builder().courseId(1L).title("Java Core").manager(owner).build();
    }

    @Test
    @DisplayName("[Normal] list - returns paged exams for manager")
    void list_whenValidFilters_shouldReturnPage() {
        // Arrange
        when(examRepository.findAll(any(Specification.class), any(Pageable.class))).thenReturn(Page.empty());

        // Act
        PageResponse<ExamResponse> res = service.list(manager, null, null, null, "PUBLISHED", "QUIZ", 0, 10);

        // Assert
        assertTrue(res.getContent().isEmpty());
    }

    @Test
    @DisplayName("[Abnormal] list - rejects invalid page, size, status, or examKind")
    void list_whenInvalidParameters_shouldThrowBadRequest() {
        assertThrows(BadRequestException.class, () -> service.list(manager, null, null, null, null, null, -1, 10));
        assertThrows(BadRequestException.class, () -> service.list(manager, null, null, null, null, null, 0, 101));
        assertThrows(BadRequestException.class, () -> service.list(manager, null, null, null, "INVALID", null, 0, 10));
        assertThrows(BadRequestException.class, () -> service.list(manager, null, null, null, null, "INVALID", 0, 10));
    }

    @Test
    @DisplayName("[Normal] detail - returns mapped ExamResponse for authorized manager")
    void detail_whenExists_shouldReturnExamResponse() {
        // Arrange
        Exam exam = Exam.builder()
                .examId(5L).course(course).title("Midterm").durationMinutes(30).status("DRAFT")
                .mode("EXAM").generationType("STATIC").maxScore(BigDecimal.TEN).build();
        when(examRepository.findById(5L)).thenReturn(Optional.of(exam));
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(linkRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());
        when(groupLinkRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());
        when(configRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());

        // Act
        ExamResponse res = service.detail(manager, 5L);

        // Assert
        assertEquals(5L, res.examId());
        assertEquals("Midterm", res.title());
    }

    @Test
    @DisplayName("[Abnormal] detail - throws ResourceNotFoundException when exam does not exist")
    void detail_whenExamMissing_shouldThrowNotFound() {
        // Arrange
        when(examRepository.findById(99L)).thenReturn(Optional.empty());

        // Act & Assert
        assertThrows(ResourceNotFoundException.class, () -> service.detail(manager, 99L));
    }

    @Test
    @DisplayName("[Normal] create - creates DRAFT STATIC exam with attached active question")
    void create_whenValidStaticExam_shouldSaveExamAndLinks() {
        // Arrange
        Question q = Question.builder()
                .questionId(20L).course(course).questionType("SINGLE_CHOICE")
                .status("ACTIVE").approvalStatus("APPROVED").build();
        ExamRequests.QuestionLink qLink = ExamRequests.QuestionLink.builder()
                .questionId(20L).weight(BigDecimal.ONE).orderIndex(0).build();
        ExamRequests.Create req = ExamRequests.Create.builder()
                .title("Midterm Exam")
                .courseId(1L)
                .durationMinutes(45)
                .generationType("STATIC")
                .maxScore(BigDecimal.TEN)
                .questionIds(List.of(qLink))
                .build();

        when(courseRepository.findForUpdate(1L)).thenReturn(Optional.of(course));
        when(questionRepository.findActiveWithAccessRelationsByQuestionIdIn(Set.of(20L))).thenReturn(List.of(q));
        when(examRepository.existsCourseExamByTitle(1L, "Midterm Exam", null)).thenReturn(false);
        when(userRepository.getReferenceById(10L)).thenReturn(course.getManager());
        when(examRepository.save(any(Exam.class))).thenAnswer(inv -> {
            Exam saved = inv.getArgument(0);
            saved.setExamId(5L);
            return saved;
        });
        when(linkRepository.save(any(ExamQuestion.class))).thenAnswer(inv -> {
            ExamQuestion link = inv.getArgument(0);
            link.setExamQuestionId(100L);
            return link;
        });
        when(linkRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());
        when(groupLinkRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());
        when(configRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());

        // Act
        ExamResponse res = service.create(manager, req);

        // Assert
        assertEquals(5L, res.examId());
        assertEquals("Midterm Exam", res.title());
        assertEquals("DRAFT", res.status());
        verify(linkRepository, times(1)).save(any(ExamQuestion.class));
    }

    @Test
    @DisplayName("[Normal] update - updates title and duration on DRAFT exam")
    void update_whenDraftExam_shouldApplyChanges() {
        // Arrange
        Exam exam = Exam.builder()
                .examId(5L).course(course).title("Old Title").durationMinutes(30)
                .mode("EXAM").generationType("STATIC").status("DRAFT").maxScore(BigDecimal.TEN).build();
        when(examRepository.findById(5L)).thenReturn(Optional.of(exam));
        when(examRepository.findForUpdate(5L)).thenReturn(Optional.of(exam));
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(courseRepository.findForUpdate(1L)).thenReturn(Optional.of(course));
        when(configRepository.findByExamExamIdOrderByConfigIdAsc(5L)).thenReturn(List.of());
        when(examRepository.existsCourseExamByTitle(1L, "New Title", 5L)).thenReturn(false);
        when(linkRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());
        when(groupLinkRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());
        when(configRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());

        ExamRequests.Update req = ExamRequests.Update.builder().title("New Title").durationMinutes(60).build();

        // Act
        ExamResponse res = service.update(manager, 5L, req);

        // Assert
        assertEquals("New Title", res.title());
        assertEquals(60, res.durationMinutes());
    }

    @Test
    @DisplayName("[Normal] publish - publishes DRAFT exam containing active approved question")
    void publish_whenValidDraftExam_shouldSetStatusPublished() {
        // Arrange
        Question q = Question.builder()
                .questionId(20L).course(course).questionType("SINGLE_CHOICE")
                .status("ACTIVE").approvalStatus("APPROVED").build();
        Exam exam = Exam.builder()
                .examId(5L).course(course).title("Final").durationMinutes(45).status("DRAFT")
                .mode("EXAM").generationType("STATIC").maxScore(BigDecimal.TEN).build();
        ExamQuestion link = ExamQuestion.builder().examQuestionId(100L).exam(exam).question(q).weight(BigDecimal.ONE).build();

        when(examRepository.findById(5L)).thenReturn(Optional.of(exam));
        when(examRepository.findForUpdate(5L)).thenReturn(Optional.of(exam));
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(courseRepository.findForUpdate(1L)).thenReturn(Optional.of(course));
        when(linkRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of(link));
        when(groupLinkRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());
        when(configRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());
        when(configRepository.findByExamExamIdOrderByConfigIdAsc(5L)).thenReturn(List.of());
        when(groupLinkRepository.findByExamExamIdOrderByOrderIndexAscExamGroupIdAsc(5L)).thenReturn(List.of());

        // Act
        ExamResponse.Published published = service.publish(manager, 5L, new ExamRequests.Publish("PUBLISHED"));

        // Assert
        assertEquals("PUBLISHED", published.status());
        assertNotNull(exam.getPublishedAt());
    }

    @Test
    @DisplayName("[Abnormal] publish - rejects unpublishing PUBLISHED exam or publishing empty exam")
    void publish_whenUnpublishOrEmpty_shouldThrow() {
        // Unpublish PUBLISHED -> DRAFT
        Exam published = Exam.builder().examId(5L).course(course).mode("EXAM").durationMinutes(30).status("PUBLISHED").generationType("STATIC").build();
        when(examRepository.findById(5L)).thenReturn(Optional.of(published));
        when(examRepository.findForUpdate(5L)).thenReturn(Optional.of(published));
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(courseRepository.findForUpdate(1L)).thenReturn(Optional.of(course));
        when(linkRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());
        when(groupLinkRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());
        when(configRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());

        assertThrows(ResourceConflictException.class,
                () -> service.publish(manager, 5L, new ExamRequests.Publish("DRAFT")));

        // Empty DRAFT -> PUBLISHED
        Exam emptyDraft = Exam.builder().examId(6L).course(course).mode("EXAM").durationMinutes(30).status("DRAFT").generationType("STATIC").build();
        when(examRepository.findById(6L)).thenReturn(Optional.of(emptyDraft));
        when(examRepository.findForUpdate(6L)).thenReturn(Optional.of(emptyDraft));
        when(linkRepository.findAllByExamIds(List.of(6L))).thenReturn(List.of());
        when(groupLinkRepository.findAllByExamIds(List.of(6L))).thenReturn(List.of());
        when(configRepository.findAllByExamIds(List.of(6L))).thenReturn(List.of());
        when(configRepository.findByExamExamIdOrderByConfigIdAsc(6L)).thenReturn(List.of());
        when(groupLinkRepository.findByExamExamIdOrderByOrderIndexAscExamGroupIdAsc(6L)).thenReturn(List.of());

        assertThrows(BadRequestException.class,
                () -> service.publish(manager, 6L, new ExamRequests.Publish("PUBLISHED")));
    }

    @Test
    @DisplayName("[Normal] delete - deletes DRAFT exam and cleans up links/configs")
    void delete_whenDraftExam_shouldDeleteChildrenAndExam() {
        // Arrange
        Exam draft = Exam.builder().examId(5L).course(course).mode("EXAM").status("DRAFT").build();
        when(examRepository.findById(5L)).thenReturn(Optional.of(draft));
        when(examRepository.findForUpdate(5L)).thenReturn(Optional.of(draft));
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(courseRepository.findForUpdate(1L)).thenReturn(Optional.of(course));

        // Act
        service.delete(manager, 5L);

        // Assert
        verify(configsDelete(5L), times(1)).deleteByExamExamId(5L);
        verify(linkRepository, times(1)).deleteByExamExamId(5L);
        verify(examRepository, times(1)).delete(draft);
    }

    private ExamConfigRepository configsDelete(Long ignored) {
        return configRepository;
    }

    @Test
    @DisplayName("[Normal] updateQuestionWeight & removeQuestion - updates weight and removes link")
    void updateWeightAndRemoveQuestion_whenDraft_shouldSucceed() {
        // Arrange
        Exam draft = Exam.builder().examId(5L).course(course).mode("EXAM").status("DRAFT").build();
        Question q = Question.builder().questionId(20L).questionType("SINGLE_CHOICE").build();
        ExamQuestion link = ExamQuestion.builder().examQuestionId(100L).exam(draft).question(q).weight(BigDecimal.ONE).orderIndex(0).build();

        when(examRepository.findById(5L)).thenReturn(Optional.of(draft));
        when(examRepository.findForUpdate(5L)).thenReturn(Optional.of(draft));
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(courseRepository.findForUpdate(1L)).thenReturn(Optional.of(course));
        when(linkRepository.findById(100L)).thenReturn(Optional.of(link));
        when(linkRepository.saveAndFlush(link)).thenReturn(link);

        // Act
        ExamResponse.QuestionLink updated = service.updateQuestionWeight(manager, 5L, 100L, new ExamRequests.QuestionWeight(BigDecimal.valueOf(2.5)));
        service.removeQuestion(manager, 5L, 100L);

        // Assert
        assertEquals(BigDecimal.valueOf(2.5), updated.weight());
        verify(linkRepository, times(1)).delete(link);
    }

    @Test
    @DisplayName("[Normal] rubric - saves criteria for ESSAY question and rejects SINGLE_CHOICE")
    void rubric_whenEssayOrMcq_shouldSaveOrThrow() {
        // MCQ throws BadRequest
        Question mcq = Question.builder().questionId(1L).course(course).questionType("SINGLE_CHOICE").build();
        when(questionRepository.findActiveById(1L)).thenReturn(Optional.of(mcq));
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        ExamRequests.Rubric req = new ExamRequests.Rubric(
                List.of(new ExamRequests.Criterion("Clarity", BigDecimal.valueOf(5), "Clear structure")), "Notes"
        );
        assertThrows(BadRequestException.class, () -> service.rubric(manager, 1L, req));

        // ESSAY saves
        Question essay = Question.builder()
                .questionId(2L).course(course).questionType("ESSAY").content("Explain OOP")
                .status("INACTIVE").scoringVersion(1).build();
        when(questionRepository.findActiveById(2L)).thenReturn(Optional.of(essay));
        when(questionValidator.sanitize(any())).thenAnswer(inv -> inv.getArgument(0));
        when(attemptAnswerRepository.existsByQuestion_QuestionId(2L)).thenReturn(false);
        when(linkRepository.existsByQuestion_QuestionIdAndExam_Status(2L, "PUBLISHED")).thenReturn(false);

        Map<String, Object> result = service.rubric(manager, 2L, req);
        assertEquals(2L, result.get("questionId"));
        assertNotNull(essay.getEssayGradingRubric());
    }

    @Test
    @DisplayName("[Normal] updateOrder - reorders standalone questions and grouped questions")
    void updateOrder_whenValidItems_shouldReorderLinks() {
        Exam draft = Exam.builder().examId(5L).course(course).mode("EXAM").status("DRAFT").generationType("STATIC").durationMinutes(30).maxScore(BigDecimal.TEN).build();
        QuestionGroup group = QuestionGroup.builder().groupId(30L).course(course).questionType("SINGLE_CHOICE").title("Reading").build();
        Question qStandalone = Question.builder().questionId(20L).course(course).questionType("SINGLE_CHOICE").status("ACTIVE").build();
        Question qChild1 = Question.builder().questionId(21L).course(course).group(group).questionType("SINGLE_CHOICE").status("ACTIVE").build();
        Question qChild2 = Question.builder().questionId(22L).course(course).group(group).questionType("SINGLE_CHOICE").status("ACTIVE").build();

        ExamQuestion eqStandalone = ExamQuestion.builder().examQuestionId(101L).exam(draft).question(qStandalone).weight(BigDecimal.ONE).orderIndex(0).build();
        ExamQuestion eqChild1 = ExamQuestion.builder().examQuestionId(102L).exam(draft).question(qChild1).weight(BigDecimal.ONE).orderIndex(0).build();
        ExamQuestion eqChild2 = ExamQuestion.builder().examQuestionId(103L).exam(draft).question(qChild2).weight(BigDecimal.ONE).orderIndex(1).build();
        ExamGroup eg = ExamGroup.builder().examGroupId(201L).exam(draft).group(group).orderIndex(1).build();

        when(examRepository.findById(5L)).thenReturn(Optional.of(draft));
        when(examRepository.findForUpdate(5L)).thenReturn(Optional.of(draft));
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(courseRepository.findForUpdate(1L)).thenReturn(Optional.of(course));
        when(groupLinkRepository.findByExamExamIdOrderByOrderIndexAscExamGroupIdAsc(5L)).thenReturn(List.of(eg));
        when(linkRepository.findByExamExamIdOrderByOrderIndexAscExamQuestionIdAsc(5L)).thenReturn(List.of(eqStandalone, eqChild1, eqChild2));
        when(linkRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of(eqStandalone, eqChild1, eqChild2));
        when(groupLinkRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of(eg));
        when(configRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());

        ExamRequests.ExamOrder req = new ExamRequests.ExamOrder();
        req.setQuestionOrder("FIXED");
        ExamRequests.OrderEntry gEntry = new ExamRequests.OrderEntry();
        gEntry.setItemType("GROUP");
        gEntry.setLinkId(201L);
        gEntry.setQuestionIds(List.of(22L, 21L));
        ExamRequests.OrderEntry qEntry = new ExamRequests.OrderEntry();
        qEntry.setItemType("QUESTION");
        qEntry.setLinkId(101L);
        req.setItems(List.of(gEntry, qEntry));

        ExamResponse res = service.updateOrder(manager, 5L, req);
        assertEquals(0, eg.getOrderIndex());
        assertEquals(1, eqStandalone.getOrderIndex());
        assertEquals(0, eqChild2.getOrderIndex());
        assertEquals(1, eqChild1.getOrderIndex());
        assertNotNull(res);
    }

    @Test
    @DisplayName("[Normal] addQuestion, addGroup, removeGroup, and removeAllQuestions - manage exam links")
    void manageLinks_whenDraft_shouldAddAndRemove() {
        Exam draft = Exam.builder().examId(5L).course(course).mode("EXAM").status("DRAFT").generationType("STATIC").build();
        Question q = Question.builder().questionId(20L).course(course).questionType("SINGLE_CHOICE").status("ACTIVE").build();
        QuestionGroup group = QuestionGroup.builder().groupId(30L).course(course).questionType("SINGLE_CHOICE").title("Reading").build();
        Question gq = Question.builder().questionId(21L).course(course).group(group).questionType("SINGLE_CHOICE").status("ACTIVE").build();
        ExamQuestion savedLink = ExamQuestion.builder().examQuestionId(101L).exam(draft).question(q).weight(BigDecimal.ONE).orderIndex(0).build();
        ExamGroup savedGroup = ExamGroup.builder().examGroupId(201L).exam(draft).group(group).orderIndex(1).build();

        when(examRepository.findById(5L)).thenReturn(Optional.of(draft));
        when(examRepository.findForUpdate(5L)).thenReturn(Optional.of(draft));
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(courseRepository.findForUpdate(1L)).thenReturn(Optional.of(course));
        when(questionRepository.findActiveById(20L)).thenReturn(Optional.of(q));
        when(linkRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());
        when(groupLinkRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());
        when(linkRepository.saveAndFlush(any(ExamQuestion.class))).thenReturn(savedLink);
        when(linkRepository.save(any(ExamQuestion.class))).thenReturn(savedLink);

        ExamResponse.QuestionLink qLink = service.addQuestion(manager, 5L, new ExamRequests.QuestionLink(20L, BigDecimal.ONE, null));
        assertEquals(101L, qLink.examQuestionId());

        when(groupRepository.findById(30L)).thenReturn(Optional.of(group));
        when(groupLinkRepository.findByExamExamIdOrderByOrderIndexAscExamGroupIdAsc(5L)).thenReturn(List.of());
        when(questionRepository.findByGroupGroupIdOrderByQuestionIdAsc(30L)).thenReturn(List.of(gq));
        when(groupLinkRepository.saveAndFlush(any(ExamGroup.class))).thenReturn(savedGroup);

        ExamRequests.GroupLink glReq = new ExamRequests.GroupLink();
        glReq.setGroupId(30L);
        ExamRequests.GroupQuestionPoint gp = new ExamRequests.GroupQuestionPoint();
        gp.setQuestionId(21L);
        gp.setWeight(BigDecimal.ONE);
        glReq.setQuestions(List.of(gp));

        ExamResponse.GroupLink gLink = service.addGroup(manager, 5L, glReq);
        assertEquals(201L, gLink.examGroupId());

        when(groupLinkRepository.findById(201L)).thenReturn(Optional.of(savedGroup));
        when(linkRepository.findByExamExamIdAndQuestionQuestionId(5L, 21L)).thenReturn(Optional.of(savedLink));
        service.removeGroup(manager, 5L, 201L);
        verify(groupLinkRepository).delete(savedGroup);

        service.removeAllQuestions(manager, 5L);
        verify(linkRepository).deleteByExamExamId(5L);
        verify(groupLinkRepository).deleteByExamExamId(5L);
    }

    @Test
    @DisplayName("[Normal] importQuestions - dryRun and real TXT import reuse/create questions")
    void importQuestions_whenTxtValid_shouldParseAndAttach() {
        com.examprep.entities.Module mod = com.examprep.entities.Module.builder().moduleId(2L).course(course).title("M1").build();
        Exam draft = Exam.builder().examId(5L).course(course).module(mod).mode("EXAM").status("DRAFT").generationType("STATIC").build();
        when(examRepository.findById(5L)).thenReturn(Optional.of(draft));
        when(examRepository.findForUpdate(5L)).thenReturn(Optional.of(draft));
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(courseRepository.findForUpdate(1L)).thenReturn(Optional.of(course));

        QuestionCreateRequest parsedReq = QuestionCreateRequest.builder().questionType("SINGLE_CHOICE").content("Q1").difficulty("EASY").build();
        com.examprep.util.importer.TemplateBlockParser.RawBlock raw = mock(com.examprep.util.importer.TemplateBlockParser.RawBlock.class);
        when(templateBlockParser.parseBlocks(anyList())).thenReturn(List.of(raw));
        when(templateQuestionMapper.mapAndValidateBlock(raw, 1)).thenReturn(ImportBlockResult.builder().questionData(parsedReq).build());

        MockMultipartFile txt = new MockMultipartFile("file", "questions.txt", "text/plain", "[TYPE: SINGLE_CHOICE]\nQ1. Test".getBytes());

        ExamResponse.Imported dry = service.importQuestions(manager, 5L, txt, true, List.of());
        assertEquals(1, dry.imported());

        when(questionService.contentHash(parsedReq)).thenReturn("hash-1");
        when(questionRepository.findActiveByCourseAndContentHashes(eq(1L), anySet())).thenReturn(List.of());
        when(userRepository.findById(10L)).thenReturn(Optional.of(User.builder().userId(10L).build()));
        when(questionService.createQuestionsBatch(eq(1L), eq(2L), anyList(), any()))
                .thenReturn(List.of(QuestionDetailDto.builder().questionId(90L).build()));
        when(questionRepository.getReferenceById(90L)).thenReturn(Question.builder().questionId(90L).course(course).questionType("SINGLE_CHOICE").status("ACTIVE").build());
        when(linkRepository.saveAndFlush(any(ExamQuestion.class))).thenAnswer(inv -> {
            ExamQuestion eq = inv.getArgument(0);
            eq.setExamQuestionId(300L);
            return eq;
        });
        when(linkRepository.save(any(ExamQuestion.class))).thenAnswer(inv -> {
            ExamQuestion eq = inv.getArgument(0);
            eq.setExamQuestionId(300L);
            return eq;
        });

        ExamResponse.Imported imported = service.importQuestions(manager, 5L, txt, false, List.of());
        assertEquals(1, imported.imported());
        assertEquals(List.of(90L), imported.questionIds());
    }

    @Test
    @DisplayName("[Normal] update - updates description on PUBLISHED exam and replaces configs on DRAFT exam")
    void update_whenNonStructuralAndStructuralWithConfigs_shouldUpdateSuccessfully() {
        Exam published = Exam.builder().examId(5L).course(course).title("Midterm").durationMinutes(45)
                .mode("EXAM").generationType("STATIC").questionOrder("FIXED")
                .maxScore(BigDecimal.TEN).passMark(BigDecimal.valueOf(5)).status("PUBLISHED").build();
        when(examRepository.findById(5L)).thenReturn(Optional.of(published));
        when(examRepository.findForUpdate(5L)).thenReturn(Optional.of(published));
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(courseRepository.findForUpdate(1L)).thenReturn(Optional.of(course));
        when(configRepository.findByExamExamIdOrderByConfigIdAsc(5L)).thenReturn(List.of());

        ExamRequests.Update nonStruct = new ExamRequests.Update();
        nonStruct.setDescription("Updated desc");
        ExamResponse res1 = service.update(manager, 5L, nonStruct);
        assertEquals("Updated desc", res1.description());

        // Structural update on DRAFT RANDOM exam with configs
        Exam draft = Exam.builder().examId(6L).course(course).title("Old").durationMinutes(30)
                .mode("EXAM").generationType("RANDOM").questionOrder("FIXED")
                .maxScore(BigDecimal.TEN).passMark(BigDecimal.valueOf(5)).status("DRAFT").build();
        com.examprep.entities.ExamConfig oldCfg = com.examprep.entities.ExamConfig.builder().configId(1L).exam(draft)
                .questionType("SINGLE_CHOICE").difficulty("EASY").numberOfQuestions(2).build();
        ExamRequests.Config newCfg = new ExamRequests.Config();
        newCfg.setQuestionType("SINGLE_CHOICE");
        newCfg.setDifficulty("MEDIUM");
        newCfg.setNumberOfQuestions(3);

        when(examRepository.findById(6L)).thenReturn(Optional.of(draft));
        when(examRepository.findForUpdate(6L)).thenReturn(Optional.of(draft));
        when(configRepository.findByExamExamIdOrderByConfigIdAsc(6L)).thenReturn(List.of(oldCfg));
        when(examRepository.existsCourseExamByTitle(1L, "New Title", 6L)).thenReturn(false);
        when(questionRepository.countDrawable(1L, null, "SINGLE_CHOICE", "MEDIUM")).thenReturn(4L);

        ExamRequests.Update struct = new ExamRequests.Update();
        struct.setConfigs(List.of(newCfg));
        ExamResponse res2 = service.update(manager, 6L, struct);
        assertEquals("Old", res2.title());
        verify(configRepository).deleteByExamExamId(6L);
        verify(configRepository).save(any());
    }

    @Test
    @DisplayName("[Normal] removeQuestion - removes standalone question link from DRAFT exam")
    void removeQuestion_whenDraftExam_shouldDeleteLink() {
        Exam draft = Exam.builder().examId(5L).course(course).status("DRAFT").build();
        Question q = Question.builder().questionId(20L).course(course).build();
        ExamQuestion eq = ExamQuestion.builder().examQuestionId(100L).exam(draft).question(q).build();
        when(examRepository.findById(5L)).thenReturn(Optional.of(draft));
        when(examRepository.findForUpdate(5L)).thenReturn(Optional.of(draft));
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(courseRepository.findForUpdate(1L)).thenReturn(Optional.of(course));
        when(linkRepository.findById(100L)).thenReturn(Optional.of(eq));

        service.removeQuestion(manager, 5L, 100L);
        verify(linkRepository).delete(eq);
    }

    @Test
    @DisplayName("[Normal] create - creates RANDOM exam with rule configs and validates question bank")
    void create_whenRandomExamWithConfigs_shouldValidateRulesAndSave() {
        ExamRequests.Config cfg = new ExamRequests.Config();
        cfg.setQuestionType("SINGLE_CHOICE");
        cfg.setDifficulty("EASY");
        cfg.setNumberOfQuestions(2);

        ExamRequests.Create req = new ExamRequests.Create();
        req.setCourseId(1L);
        req.setTitle("Random Quiz");
        req.setDurationMinutes(20);
        req.setMode("EXAM");
        req.setGenerationType("RANDOM");
        req.setQuestionOrder("SHUFFLED");
        req.setMaxScore(BigDecimal.TEN);
        req.setPassMark(BigDecimal.valueOf(5));
        req.setConfigs(List.of(cfg));

        when(courseRepository.findForUpdate(1L)).thenReturn(Optional.of(course));
        when(examRepository.existsCourseExamByTitle(1L, "Random Quiz", null)).thenReturn(false);
        when(questionRepository.countDrawable(1L, null, "SINGLE_CHOICE", "EASY")).thenReturn(5L);
        when(examRepository.save(any(Exam.class))).thenAnswer(inv -> {
            Exam e = inv.getArgument(0);
            e.setExamId(88L);
            return e;
        });

        ExamResponse res = service.create(manager, req);
        assertEquals(88L, res.examId());
        assertEquals("RANDOM", res.generationType());
        verify(configRepository).save(any());
    }

    @Test
    @DisplayName("[Normal] list - filters by course, module, status, kind, search and executes Specification")
    @SuppressWarnings({"unchecked", "rawtypes"})
    void list_whenFiltersProvided_shouldBuildSpecificationAndReturnPage() {
        com.examprep.entities.Module mod = com.examprep.entities.Module.builder().moduleId(10L).course(course).build();
        Exam e = Exam.builder().examId(5L).course(course).mode("EXAM").status("DRAFT").generationType("STATIC")
                .title("Midterm").durationMinutes(45).maxScore(BigDecimal.TEN).build();
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(moduleRepository.findById(10L)).thenReturn(Optional.of(mod));
        when(examRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(e)));
        when(linkRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());
        when(groupLinkRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());
        when(configRepository.findAllByExamIds(List.of(5L))).thenReturn(List.of());

        org.mockito.ArgumentCaptor<org.springframework.data.jpa.domain.Specification<Exam>> specCap =
                org.mockito.ArgumentCaptor.forClass(org.springframework.data.jpa.domain.Specification.class);

        var page = service.list(manager, "midterm", 1L, 10L, "DRAFT", "QUIZ", 0, 10);
        assertEquals(1, page.getTotalElements());

        verify(examRepository).findAll(specCap.capture(), any(org.springframework.data.domain.Pageable.class));
        jakarta.persistence.criteria.Root<Exam> root = mock(jakarta.persistence.criteria.Root.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        jakarta.persistence.criteria.Join join = mock(jakarta.persistence.criteria.Join.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        when(root.join(anyString(), any(jakarta.persistence.criteria.JoinType.class))).thenReturn(join);
        jakarta.persistence.criteria.CriteriaQuery<?> query = mock(jakarta.persistence.criteria.CriteriaQuery.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        jakarta.persistence.criteria.CriteriaBuilder cb = mock(jakarta.persistence.criteria.CriteriaBuilder.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        when(cb.lower(any())).thenReturn(mock(jakarta.persistence.criteria.Expression.class));
        when(cb.conjunction()).thenReturn(mock(jakarta.persistence.criteria.Predicate.class));
        when(cb.and(any(jakarta.persistence.criteria.Predicate[].class))).thenReturn(mock(jakarta.persistence.criteria.Predicate.class));
        assertNotNull(specCap.getValue().toPredicate(root, query, cb));
    }
}
