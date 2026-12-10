package com.examprep.services;

import com.examprep.dto.attempt.Snapshots;
import com.examprep.entities.AnswerOption;
import com.examprep.entities.Exam;
import com.examprep.entities.ExamConfig;
import com.examprep.entities.ExamGroup;
import com.examprep.entities.ExamQuestion;
import com.examprep.entities.Question;
import com.examprep.entities.QuestionGroup;
import com.examprep.exceptions.BaseException;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import com.examprep.repositories.AnswerOptionRepository;
import com.examprep.repositories.ExamConfigRepository;
import com.examprep.repositories.ExamGroupRepository;
import com.examprep.repositories.ExamQuestionRepository;
import com.examprep.repositories.QuestionGroupRepository;
import com.examprep.repositories.QuestionRepository;
import com.examprep.util.attempt.AttemptShuffler;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AttemptPaperFactoryTest {

    @Mock private ExamQuestionRepository examQuestionRepository;
    @Mock private ExamGroupRepository examGroupRepository;
    @Mock private ExamConfigRepository examConfigRepository;
    @Mock private QuestionRepository questionRepository;
    @Mock private AnswerOptionRepository answerOptionRepository;
    @Mock private QuestionGroupRepository questionGroupRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private AttemptPaperFactory factory;

    @BeforeEach
    void setUp() {
        factory = new AttemptPaperFactory(
                examQuestionRepository, examGroupRepository, examConfigRepository,
                questionRepository, answerOptionRepository, questionGroupRepository,
                objectMapper
        );
    }

    @Test
    @DisplayName("[Normal] resolve - resolves active approved fixed questions into a Paper")
    void resolve_whenFixedValidQuestions_shouldReturnPaper() {
        // Arrange
        Exam exam = Exam.builder().examId(1L).build();
        Question q = Question.builder()
                .questionId(10L).questionType("SINGLE_CHOICE").status("ACTIVE").approvalStatus("APPROVED").build();
        ExamQuestion link = ExamQuestion.builder().exam(exam).question(q).weight(BigDecimal.valueOf(2)).orderIndex(1).build();

        when(examQuestionRepository.findAllByExamIds(List.of(1L))).thenReturn(List.of(link));
        when(examGroupRepository.findAllByExamIds(List.of(1L))).thenReturn(List.of());
        when(examConfigRepository.findAllByExamIds(List.of(1L))).thenReturn(List.of());

        // Act
        AttemptPaperFactory.Paper paper = factory.resolve(exam, new AttemptShuffler(123L), 123L);

        // Assert
        assertEquals(1, paper.items().size());
        assertEquals(10L, paper.items().get(0).question().getQuestionId());
        assertEquals(BigDecimal.valueOf(2), paper.items().get(0).weight());
    }

    @Test
    @DisplayName("[Abnormal] resolve - throws BaseException when exam has no questions or invalid question state")
    void resolve_whenEmptyOrInvalidQuestion_shouldThrowBaseException() {
        // Empty exam
        Exam exam = Exam.builder().examId(1L).build();
        when(examQuestionRepository.findAllByExamIds(List.of(1L))).thenReturn(List.of());
        when(examGroupRepository.findAllByExamIds(List.of(1L))).thenReturn(List.of());
        when(examConfigRepository.findAllByExamIds(List.of(1L))).thenReturn(List.of());
        assertThrows(BaseException.class, () -> factory.resolve(exam, new AttemptShuffler(1L), 1L));

        // Unapproved question
        Question unapproved = Question.builder()
                .questionId(10L).questionType("SINGLE_CHOICE").status("ACTIVE").approvalStatus("PENDING").build();
        ExamQuestion link = ExamQuestion.builder().exam(exam).question(unapproved).weight(BigDecimal.ONE).orderIndex(1).build();
        when(examQuestionRepository.findAllByExamIds(List.of(1L))).thenReturn(List.of(link));
        assertThrows(BaseException.class, () -> factory.resolve(exam, new AttemptShuffler(1L), 1L));
    }

    @Test
    @DisplayName("[Normal] key & display - builds KeySnapshot and DisplayQuestion for MCQ, ESSAY, and CODE")
    void keyAndDisplay_whenDifferentQuestionTypes_shouldBuildSnapshots() {
        // Arrange
        Question mcq = Question.builder().questionId(1L).questionType("SINGLE_CHOICE").content("2+2?").build();
        List<AnswerOption> opts = List.of(
                AnswerOption.builder().optionId(100L).optionText("4").isCorrect(true).build(),
                AnswerOption.builder().optionId(101L).optionText("5").isCorrect(false).build()
        );
        QuestionGroup group = QuestionGroup.builder().groupId(7L).title("Math").passageText("Read carefully").build();

        // Act
        Snapshots.KeySnapshot key = factory.key(mcq, opts);
        Snapshots.DisplayQuestion display = factory.display(mcq, key, opts, 1, new AttemptShuffler(42L), group);

        // Assert
        assertEquals(List.of(100L), key.correctOptionIds());
        assertEquals(2, display.options().size());
        assertEquals("Math", display.group().title());
    }

    @Test
    @DisplayName("[Normal] read & write JSON helpers - serializes and deserializes safely")
    void jsonHelpers_whenValidOrNull_shouldRoundTripSafely() {
        // Act
        String jsonStr = factory.write(new Snapshots.KeySnapshot(List.of(1L), null, null, null, null, null));
        Snapshots.KeySnapshot parsed = factory.read(jsonStr, Snapshots.KeySnapshot.class);
        JsonNode emptyNode = factory.readResponse(" ");

        // Assert
        assertNotNull(parsed);
        assertEquals(List.of(1L), parsed.correctOptionIds());
        assertNull(emptyNode);
        assertNull(factory.read("not-json", Snapshots.KeySnapshot.class));
    }

    @Test
    @DisplayName("[Normal] key & display - builds snapshots for MATCHING, FILL_BLANK, ORDERING, ESSAY, and DIAGRAM")
    void keyAndDisplay_whenAllQuestionTypes_shouldBuildValidSnapshots() {
        AttemptShuffler shuffler = new AttemptShuffler(99L);

        // MATCHING
        Question matching = Question.builder().questionId(2L).questionType("MATCHING").content("Match pairs")
                .answerKey("{\"pairs\":[{\"left\":\"A\",\"right\":\"1\"},{\"left\":\"B\",\"right\":\"2\"}]}").build();
        Snapshots.KeySnapshot mKey = factory.key(matching, List.of());
        Snapshots.DisplayQuestion mDisp = factory.display(matching, mKey, List.of(), 1, shuffler, null);
        assertNotNull(mKey.pairs());
        assertNotNull(mDisp.matching());

        // FILL_BLANK
        Question fillBlank = Question.builder().questionId(3L).questionType("FILL_BLANK").content("Java runs on [[0]]")
                .answerKey("{\"blanks\":[{\"index\":0,\"accepted\":[\"JVM\"]}]}").build();
        Snapshots.KeySnapshot fKey = factory.key(fillBlank, List.of());
        Snapshots.DisplayQuestion fDisp = factory.display(fillBlank, fKey, List.of(), 1, shuffler, null);
        assertEquals(1, fKey.blanks().size());
        assertEquals("FILL_BLANK", fDisp.questionType());

        // ORDERING
        Question ordering = Question.builder().questionId(4L).questionType("ORDERING").content("Order steps")
                .answerKey("{\"correctOrder\":[10,11]}").build();
        List<AnswerOption> ordOpts = List.of(
                AnswerOption.builder().optionId(10L).optionText("First").orderIndex(0).build(),
                AnswerOption.builder().optionId(11L).optionText("Second").orderIndex(1).build()
        );
        Snapshots.KeySnapshot oKey = factory.key(ordering, ordOpts);
        Snapshots.DisplayQuestion oDisp = factory.display(ordering, oKey, ordOpts, 1, shuffler, null);
        assertEquals(List.of(10L, 11L), oKey.correctOrder());
        assertEquals(2, oDisp.options().size());

        // ESSAY & DIAGRAM
        Question essay = Question.builder().questionId(5L).questionType("ESSAY").content("Explain SOLID")
                .essayGradingRubric("{\"criteria\":[{\"name\":\"Clarity\",\"weight\":10}]}")
                .questionMetadata("{\"maxWords\":500}").build();
        Snapshots.KeySnapshot eKey = factory.key(essay, List.of());
        Snapshots.DisplayQuestion eDisp = factory.display(essay, eKey, List.of(), 1, shuffler, null);
        assertNotNull(eKey.rubric());
        assertNotNull(eDisp.answerSpace());

        Question diagram = Question.builder().questionId(6L).questionType("DIAGRAM").content("Draw UML")
                .questionMetadata("{\"starterXml\":\"<mxfile/>\"}").build();
        Snapshots.KeySnapshot dKey = factory.key(diagram, List.of());
        Snapshots.DisplayQuestion dDisp = factory.display(diagram, dKey, List.of(), 1, shuffler, null);
        assertEquals("DIAGRAM", dDisp.questionType());
    }

    @Test
    @DisplayName("[Normal] resolve - resolves ExamGroup and RANDOM ExamConfig rules")
    void resolve_whenGroupAndRandomConfigExist_shouldIncludeQuestions() {
        Exam exam = Exam.builder().examId(1L).generationType("MIXED")
                .course(com.examprep.entities.Course.builder().courseId(5L).build()).build();
        QuestionGroup group = QuestionGroup.builder().groupId(30L).title("Reading").passageText("Passage").build();
        Question gq = Question.builder().questionId(11L).group(group).questionType("SINGLE_CHOICE")
                .status("ACTIVE").approvalStatus("APPROVED").build();
        ExamGroup eg = ExamGroup.builder().exam(exam).group(group).orderIndex(0).build();

        Question randQ = Question.builder().questionId(12L).questionType("SINGLE_CHOICE")
                .status("ACTIVE").approvalStatus("APPROVED").build();
        ExamConfig cfg = ExamConfig.builder().exam(exam).questionType("SINGLE_CHOICE").numberOfQuestions(1)
                .weightEach(BigDecimal.ONE).build();

        when(examQuestionRepository.findAllByExamIds(List.of(1L))).thenReturn(List.of());
        when(examGroupRepository.findAllByExamIds(List.of(1L))).thenReturn(List.of(eg));
        when(questionRepository.findAllByGroupIds(List.of(30L))).thenReturn(List.of(gq));
        when(examConfigRepository.findAllByExamIds(List.of(1L))).thenReturn(List.of(cfg));
        when(questionRepository.findDrawableIds(eq(5L), isNull(), eq("SINGLE_CHOICE"), isNull()))
                .thenReturn(List.of(12L));
        when(questionRepository.findAllByQuestionIdIn(anyCollection())).thenReturn(List.of(randQ));

        AttemptPaperFactory.Paper paper = factory.resolve(exam, new AttemptShuffler(7L), 7L);
        assertEquals(2, paper.items().size());
    }

    @Test
    @DisplayName("[Normal] optionsOf & groupsOf - bulk loads options and question groups")
    void optionsOfAndGroupsOf_whenQuestionsPresent_shouldGroupByIds() {
        QuestionGroup grp = QuestionGroup.builder().groupId(30L).title("Passage").build();
        Question q1 = Question.builder().questionId(11L).group(grp).build();
        AnswerOption opt = AnswerOption.builder().optionId(101L).question(q1).optionText("A").build();

        when(answerOptionRepository.findByQuestionIds(anyCollection())).thenReturn(List.of(opt));
        when(questionGroupRepository.findAllById(anyCollection())).thenReturn(List.of(grp));

        var opts = factory.optionsOf(List.of(q1));
        var grps = factory.groupsOf(List.of(q1));
        assertEquals(1, opts.get(11L).size());
        assertEquals("Passage", grps.get(30L).getTitle());
        assertTrue(factory.optionsOf(List.of()).isEmpty());
        assertTrue(factory.groupsOf(List.of()).isEmpty());
    }
}
