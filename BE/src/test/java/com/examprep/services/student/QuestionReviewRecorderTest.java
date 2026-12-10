package com.examprep.services.student;

import com.examprep.entities.AnswerOption;
import com.examprep.entities.Question;
import com.examprep.entities.StudentQuestionReview;
import com.examprep.entities.User;
import com.examprep.repositories.AnswerOptionRepository;
import com.examprep.repositories.StudentQuestionReviewRepository;
import com.examprep.repositories.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("QuestionReviewRecorder Unit Tests")
class QuestionReviewRecorderTest {

    @Mock
    private StudentQuestionReviewRepository reviewRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private AnswerOptionRepository optionRepository;
    @Mock
    private JdbcTemplate jdbcTemplate;

    private QuestionReviewRecorder recorder;
    private Question choiceQuestion;

    @BeforeEach
    void setUp() {
        recorder = new QuestionReviewRecorder(reviewRepository, userRepository, optionRepository, new ObjectMapper(), jdbcTemplate);
        choiceQuestion = Question.builder().questionId(1L).questionType("MULTIPLE_CHOICE").content("q").build();
    }

    private StudentQuestionReview buildReviewRow(String status, int wrongCount, int streak) {
        return StudentQuestionReview.builder()
                .reviewId(9L)
                .question(choiceQuestion)
                .status(status)
                .bookmark(false)
                .wrongCount(wrongCount)
                .correctStreak(streak)
                .firstWrongAt(Instant.EPOCH)
                .lastPracticedAt(Instant.EPOCH)
                .build();
    }

    @Test
    @DisplayName("[Normal] record - creates WRONG_BOOKMARKED row with readable option text on wrong answer")
    void record_whenWrongAnswerAndNoExistingRow_shouldCreateWrongBookmarkedRow() {
        // Arrange
        when(reviewRepository.findByStudent_UserIdAndQuestion_QuestionId(5L, 1L)).thenReturn(Optional.empty());
        when(userRepository.getReferenceById(5L)).thenReturn(User.builder().userId(5L).build());
        when(optionRepository.findByQuestionIds(List.of(1L))).thenReturn(List.of(
                AnswerOption.builder().optionId(14L).optionText("Override").build(),
                AnswerOption.builder().optionId(15L).optionText("Overload").build()
        ));

        // Act
        recorder.record(5L, choiceQuestion, false, "{\"selectedOptionIds\":[15,14]}");

        // Assert
        verify(reviewRepository, times(1)).save(argThat(r ->
                "WRONG_BOOKMARKED".equals(r.getStatus())
                        && r.getWrongCount() == 1
                        && "Overload, Override".equals(r.getLastWrongChoice())
                        && r.getCorrectStreak() == 0
        ));
    }

    @Test
    @DisplayName("[Normal] record - resolves row after 2 consecutive right answers and resets streak on wrong")
    void record_whenAlternatingCorrectAndWrong_shouldUpdateStreakAndResolveAfterTwoCorrect() {
        // Arrange
        StudentQuestionReview row = buildReviewRow("WRONG_BOOKMARKED", 3, 0);
        when(reviewRepository.findByStudent_UserIdAndQuestion_QuestionId(5L, 1L)).thenReturn(Optional.of(row));

        // Act & Assert - 1st right answer
        recorder.record(5L, choiceQuestion, true, null);
        assertEquals("WRONG_BOOKMARKED", row.getStatus());
        assertEquals(1, row.getCorrectStreak());
        assertTrue(row.getLastPracticedAt().isAfter(Instant.EPOCH));

        // Act & Assert - wrong answer resets streak
        recorder.record(5L, choiceQuestion, false, "{\"selectedOptionIds\":[]}");
        assertEquals(0, row.getCorrectStreak());
        assertEquals(4, row.getWrongCount());
        assertEquals("(blank)", row.getLastWrongChoice());

        // Act & Assert - 2 consecutive right answers resolve row
        recorder.record(5L, choiceQuestion, true, null);
        recorder.record(5L, choiceQuestion, true, null);
        assertEquals("ANSWERED_BOOKMARKED", row.getStatus());
    }

    @Test
    @DisplayName("[Boundary] record - does nothing when right answer has no existing review row")
    void record_whenRightAnswerWithoutExistingRow_shouldNotSave() {
        // Arrange
        when(reviewRepository.findByStudent_UserIdAndQuestion_QuestionId(5L, 1L)).thenReturn(Optional.empty());

        // Act
        recorder.record(5L, choiceQuestion, true, null);

        // Assert
        verify(reviewRepository, never()).save(any());
    }

    @Test
    @DisplayName("[Normal] describe - formats FILL_BLANK, MATCHING, ESSAY, DIAGRAM, and legacy text")
    void describe_whenGivenDifferentQuestionTypes_shouldFormatReadableSummary() {
        // Arrange
        Question blank = Question.builder().questionId(2L).questionType("FILL_BLANK").build();
        Question match = Question.builder().questionId(3L).questionType("MATCHING").build();
        Question essay = Question.builder().questionId(4L).questionType("ESSAY").build();
        Question diagram = Question.builder().questionId(5L).questionType("DIAGRAM").build();

        // Act & Assert
        assertEquals("(1) int / Integer; (2) x",
                recorder.describe(blank, "{\"blanks\":{\"1\":[\"int\",\"Integer\"],\"2\":\"x\"}}"));
        assertEquals("a → 1; b → 2",
                recorder.describe(match, "{\"matches\":[{\"left\":\"a\",\"right\":\"1\"},{\"left\":\"b\",\"right\":\"2\"}]}"));
        assertEquals("x".repeat(500),
                recorder.describe(essay, "{\"text\":\"" + "x".repeat(600) + "\"}"));
        assertEquals("(drawing)",
                recorder.describe(diagram, "{\"drawioXml\":\"<mxfile/>\"}"));
        assertEquals("legacy",
                recorder.describe(essay, "legacy"));
    }

    @Test
    @DisplayName("[Boundary] rubricPassed - passes at >= 50% of max points and rejects null/zero max")
    void rubricPassed_whenHalfOrMorePoints_shouldReturnTrue() {
        // Act & Assert
        assertTrue(QuestionReviewRecorder.rubricPassed(new BigDecimal("0.25"), new BigDecimal("0.50")));
        assertFalse(QuestionReviewRecorder.rubricPassed(new BigDecimal("0.24"), new BigDecimal("0.50")));
        assertTrue(QuestionReviewRecorder.rubricPassed(BigDecimal.ONE, BigDecimal.ZERO));
        assertFalse(QuestionReviewRecorder.rubricPassed(BigDecimal.ZERO, BigDecimal.ZERO));
        assertFalse(QuestionReviewRecorder.rubricPassed(null, BigDecimal.ONE));
    }

    @Test
    @DisplayName("[Normal] recordBatch - bulk updates resolved streaks and creates new wrong rows")
    void recordBatch_whenMixedOutcomes_shouldBulkSaveUpdates() {
        Question qWrongExisting = Question.builder().questionId(10L).questionType("ORDERING").build();
        Question qNewWrong = Question.builder().questionId(11L).questionType("SINGLE_CHOICE").build();
        Question qDiagEssay = Question.builder().questionId(12L).questionType("DIAGRAM_ESSAY").build();
        StudentQuestionReview existing = StudentQuestionReview.builder()
                .reviewId(1L).question(qWrongExisting).status("WRONG_BOOKMARKED")
                .wrongCount(1).correctStreak(1).bookmark(false).build();

        when(reviewRepository.findByStudent_UserIdAndQuestion_QuestionIdIn(eq(5L), anyList()))
                .thenReturn(List.of(existing));
        when(usersRepositoryLockHelper()).thenReturn(Optional.of(User.builder().userId(5L).build()));
        when(userRepository.getReferenceById(5L)).thenReturn(User.builder().userId(5L).build());
        when(optionRepository.findByQuestionIds(List.of(11L))).thenReturn(List.of(
                AnswerOption.builder().optionId(101L).optionText("Opt A").build()
        ));

        recorder.recordBatch(5L, List.of(
                new QuestionReviewRecorder.ReviewEntry(qWrongExisting, true, null),
                new QuestionReviewRecorder.ReviewEntry(qNewWrong, false, "{\"selectedOptionIds\":[101]}"),
                new QuestionReviewRecorder.ReviewEntry(qDiagEssay, false, "{\"text\":\"Ans\",\"drawioXml\":\"<mx/>\"}")
        ));

        assertEquals("ANSWERED_BOOKMARKED", existing.getStatus());
        assertEquals(2, existing.getCorrectStreak());
        verify(jdbcTemplate).batchUpdate(
                anyString(),
                argThat((java.util.Collection<StudentQuestionReview> rows) -> rows.size() == 2),
                eq(100),
                any()
        );
    }

    private Optional<User> usersRepositoryLockHelper() {
        return userRepository.findForUpdate(5L);
    }

    @Test
    @DisplayName("[Normal] describeKey - formats options, order, blanks and pairs from keySnapshot")
    void describeKey_whenAllFormatsPresent_shouldFormatExpectedAnswer() {
        java.util.Map<Long, String> opts = java.util.Map.of(1L, "First", 2L, "Second");
        String json = "{\"correctOptionIds\":[1],\"correctOrder\":[1,2],\"blanks\":[{\"accepted\":[\"java\",\"Java\"]}],\"pairs\":[{\"left\":\"A\",\"right\":\"1\"}]}";
        String res = recorder.describeKey(json, opts);
        assertTrue(res.contains("First"));
        assertTrue(res.contains("First → Second"));
        assertTrue(res.contains("java / Java"));
        assertTrue(res.contains("A → 1"));
    }
}
