package com.examprep.services.student;

import com.examprep.dto.PageResponse;
import com.examprep.dto.student.StudentDeckDtos;
import com.examprep.entities.Course;
import com.examprep.entities.Deck;
import com.examprep.entities.Flashcard;
import com.examprep.entities.User;
import com.examprep.exceptions.BadRequestException;
import com.examprep.exceptions.ResourceConflictException;
import com.examprep.repositories.AttemptAnswerRepository;
import com.examprep.repositories.CourseRepository;
import com.examprep.repositories.DeckBookmarkRepository;
import com.examprep.repositories.DeckRepository;
import com.examprep.repositories.EnrollmentRepository;
import com.examprep.repositories.ExamAttemptRepository;
import com.examprep.repositories.FlashcardRepository;
import com.examprep.repositories.ModuleRepository;
import com.examprep.repositories.UserCardProgressRepository;
import com.examprep.repositories.UserRepository;
import com.examprep.util.FlashcardPdfWriter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StudentDeckServiceTest {

    @Mock private DeckRepository deckRepository;
    @Mock private FlashcardRepository cardRepository;
    @Mock private UserCardProgressRepository progressRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private EnrollmentRepository enrollmentRepository;
    @Mock private UserRepository userRepository;
    @Mock private ModuleRepository moduleRepository;
    @Mock private ExamAttemptRepository attemptRepository;
    @Mock private AttemptAnswerRepository answerRepository;
    @Mock private FlashcardPdfWriter pdfWriter;
    @Mock private Validator validator;
    @Mock private DeckBookmarkRepository bookmarkRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private StudentDeckService service;

    @BeforeEach
    void setUp() {
        service = new StudentDeckService(
                deckRepository, cardRepository, progressRepository,
                courseRepository, enrollmentRepository, userRepository,
                moduleRepository, attemptRepository, answerRepository,
                objectMapper, pdfWriter, validator, bookmarkRepository
        );
    }

    @Test
    @DisplayName("[Normal] create - creates personal deck for student")
    void create_whenPersonalDeck_shouldSaveAndReturnDeckView() {
        // Arrange
        User student = User.builder().userId(100L).build();
        when(userRepository.getReferenceById(100L)).thenReturn(student);
        when(deckRepository.saveAndFlush(any(Deck.class))).thenAnswer(inv -> {
            Deck d = inv.getArgument(0);
            d.setDeckId(1L);
            return d;
        });

        StudentDeckDtos.DeckCreate req = new StudentDeckDtos.DeckCreate("Java Basics", "Core syntax", "FLASHCARD", null, null);

        // Act
        StudentDeckDtos.DeckView view = service.create(100L, req);

        // Assert
        assertEquals(1L, view.deckId());
        assertEquals("Java Basics", view.title());
        assertEquals("FLASHCARD", view.mode());
    }

    @Test
    @DisplayName("[Abnormal] update - throws ResourceConflictException when changing mode of non-empty deck")
    void update_whenChangingModeOnNonEmptyDeck_shouldThrowConflict() {
        // Arrange
        User owner = User.builder().userId(100L).build();
        Deck deck = Deck.builder().deckId(1L).user(owner).mode("FLASHCARD").reviewStatus("DRAFT").build();
        when(deckRepository.findForUpdate(1L)).thenReturn(Optional.of(deck));
        when(cardRepository.countByDeckDeckId(1L)).thenReturn(3L);

        StudentDeckDtos.DeckUpdate req = new StudentDeckDtos.DeckUpdate(null, null, "CODE_SNIPPET", null, null);

        // Act & Assert
        assertThrows(ResourceConflictException.class, () -> service.update(100L, 1L, req));
    }

    @Test
    @DisplayName("[Normal] delete - deletes cards, progress, and deck when not APPROVED")
    void delete_whenNotApproved_shouldDeleteDeckAndChildren() {
        // Arrange
        User owner = User.builder().userId(100L).build();
        Deck deck = Deck.builder().deckId(1L).user(owner).reviewStatus("PENDING_REVIEW").build();
        when(deckRepository.findForUpdate(1L)).thenReturn(Optional.of(deck));

        // Act
        service.delete(100L, 1L);

        // Assert
        verify(progressRepository, times(1)).deleteByDeck(1L);
        verify(cardRepository, times(1)).deleteByDeck(1L);
        verify(deckRepository, times(1)).delete(deck);
    }

    @Test
    @DisplayName("[Normal] list - returns MINE decks page and rejects invalid scope/mode")
    void list_whenMineScope_shouldReturnPagedDecks() {
        // Arrange
        User owner = User.builder().userId(100L).fullName("Student").build();
        Deck deck = Deck.builder().deckId(1L).user(owner).title("OOP").mode("FLASHCARD").visibility("PRIVATE").build();
        when(deckRepository.findOwnedDecks(eq(100L), eq(""), anyString(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(deck)));
        when(cardRepository.countByDecks(List.of(1L))).thenReturn(List.of());
        when(progressRepository.countKnownByDecks(100L, List.of(1L))).thenReturn(List.of());
        when(progressRepository.countStarredByDecks(100L, List.of(1L))).thenReturn(List.of());

        // Act
        PageResponse<StudentDeckDtos.DeckListItem> res = service.list(100L, "MINE", null, "oop", null, 0, 10);

        // Assert
        assertEquals(1, res.getContent().size());
        assertEquals("OOP", res.getContent().get(0).title());
        assertThrows(BadRequestException.class, () -> service.list(100L, "INVALID", null, null, null, 0, 10));
    }

    @Test
    @DisplayName("[Normal] updateCard - updates FLASHCARD card fields using JsonNode")
    void updateCard_whenValidFlashcardUpdate_shouldPersistChanges() throws Exception {
        // Arrange
        User owner = User.builder().userId(100L).build();
        Deck deck = Deck.builder().deckId(1L).user(owner).mode("FLASHCARD").build();
        Flashcard card = Flashcard.builder().cardId(10L).deck(deck).frontText("Old Q").backText("Old A").position(1).build();
        JsonNode body = objectMapper.readTree("{\"frontText\":\"New Q\",\"backText\":\"New A\"}");

        when(cardRepository.findDetail(10L)).thenReturn(Optional.of(card));
        when(deckRepository.findForUpdate(1L)).thenReturn(Optional.of(deck));
        when(validator.validate(any(StudentDeckDtos.CardWrite.class))).thenReturn(Set.of());

        // Act
        StudentDeckDtos.CardView view = service.updateCard(100L, 10L, body);

        // Assert
        assertEquals("New Q", view.frontText());
        assertEquals("New A", view.backText());
        verify(cardRepository, times(1)).flush();
    }

    @Test
    @DisplayName("[Normal] detail, addCard, deleteCard, toggleBookmark, and copyDeck - full deck operations")
    void deckOperations_whenOwnedOrPublic_shouldSucceed() {
        User owner = User.builder().userId(100L).fullName("Student").build();
        Deck deck = Deck.builder().deckId(1L).user(owner).title("Java").mode("FLASHCARD")
                .visibility("PRIVATE").reviewStatus("DRAFT").build();
        Flashcard c1 = Flashcard.builder().cardId(10L).deck(deck).frontText("Q1").backText("A1").position(0).build();

        when(deckRepository.findDetail(1L)).thenReturn(Optional.of(deck));
        when(deckRepository.findForUpdate(1L)).thenReturn(Optional.of(deck));
        when(cardRepository.countByDeckDeckId(1L)).thenReturn(1L);
        when(cardRepository.findByDeckDeckIdOrderByPositionAscCardIdAsc(1L)).thenReturn(List.of(c1));
        when(progressRepository.countKnownByDecks(100L, List.of(1L))).thenReturn(List.of());
        when(progressRepository.countStarredByDecks(100L, List.of(1L))).thenReturn(List.of());
        when(bookmarkRepository.existsByDeck_DeckIdAndUser_UserId(1L, 100L)).thenReturn(false);

        StudentDeckDtos.DeckDetail detail = service.detail(100L, 1L);
        assertEquals(1L, detail.cardCount());

        when(cardRepository.maxPosition(1L)).thenReturn(0);
        when(cardRepository.saveAndFlush(any(Flashcard.class))).thenAnswer(inv -> {
            Flashcard f = inv.getArgument(0);
            f.setCardId(11L);
            return f;
        });
        StudentDeckDtos.CardView added = service.addCard(100L, 1L, new StudentDeckDtos.CardWrite("Q2", "A2", null, null, null, null));
        assertEquals(11L, added.cardId());

        when(cardRepository.findDetail(10L)).thenReturn(Optional.of(c1));
        service.deleteCard(100L, 10L);
        verify(cardRepository).delete(c1);

        when(userRepository.getReferenceById(100L)).thenReturn(owner);
        StudentDeckDtos.BookmarkResponse bm = service.toggleBookmark(100L, 1L);
        assertTrue(bm.isBookmarked());

        deck.setVisibility("PUBLIC");
        deck.setReviewStatus("APPROVED");
        when(deckRepository.saveAndFlush(any(Deck.class))).thenAnswer(inv -> {
            Deck d = inv.getArgument(0);
            d.setDeckId(2L);
            return d;
        });
        StudentDeckDtos.CopyDeckResponse copied = service.copyDeck(100L, 1L, new StudentDeckDtos.CopyDeckRequest("Copy Java"));
        assertEquals(2L, copied.newDeckId());
    }

    @Test
    @DisplayName("[Normal] update, updateCard, requestPublish, withdrawReview - manages deck metadata and visibility")
    void updateAndPublishLifecycle_whenOwned_shouldUpdateAndTogglePublic() {
        User owner = User.builder().userId(100L).fullName("Student").build();
        Course course = Course.builder().courseId(5L).title("Java").isPublished(true).build();
        Deck deck = Deck.builder().deckId(1L).user(owner).title("Old").mode("FLASHCARD")
                .visibility(Deck.VISIBILITY_PRIVATE).reviewStatus("DRAFT").build();
        Flashcard c1 = Flashcard.builder().cardId(10L).deck(deck).frontText("Q1").backText("A1").position(0).build();

        when(deckRepository.findForUpdate(1L)).thenReturn(Optional.of(deck));
        when(cardsRepositoryOrCardRepo()).thenReturn(1L);
        when(courseRepository.findById(5L)).thenReturn(Optional.of(course));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(true);

        StudentDeckDtos.DeckView updated = service.update(100L, 1L,
                new StudentDeckDtos.DeckUpdate("New Title", "Desc", "FLASHCARD", 5L, null));
        assertEquals("New Title", updated.title());

        when(cardRepository.findDetail(10L)).thenReturn(Optional.of(c1));
        com.fasterxml.jackson.databind.JsonNode cardPatch = new com.fasterxml.jackson.databind.ObjectMapper()
                .createObjectNode().put("frontText", "Q1-new").put("backText", "A1-new");
        StudentDeckDtos.CardView editedCard = service.updateCard(100L, 10L, cardPatch);
        assertEquals("Q1-new", editedCard.frontText());

        StudentDeckDtos.PublishRequestView pub = service.requestPublish(100L, 1L);
        assertEquals(Deck.VISIBILITY_PUBLIC, pub.visibility());

        StudentDeckDtos.PublishRequestView priv = service.withdrawReview(100L, 1L);
        assertEquals(Deck.VISIBILITY_PRIVATE, priv.visibility());
    }

    private Long cardsRepositoryOrCardRepo() {
        return cardRepository.countByDeckDeckId(1L);
    }

    @Test
    @DisplayName("[Normal] cardFromQuestion - saves flashcard from submitted attempt answer")
    void cardFromQuestion_whenSubmittedAnswer_shouldCreateCard() {
        User owner = User.builder().userId(100L).fullName("Student").build();
        Course course = Course.builder().courseId(5L).title("Java").isPublished(true).build();
        Deck deck = Deck.builder().deckId(1L).user(owner).title("Java").mode("FLASHCARD")
                .visibility(Deck.VISIBILITY_PRIVATE).build();
        com.examprep.entities.Exam exam = com.examprep.entities.Exam.builder().examId(9L).course(course).build();
        com.examprep.entities.ExamAttempt attempt = com.examprep.entities.ExamAttempt.builder()
                .attemptId(50L).user(owner).exam(exam).status("SUBMITTED").build();
        com.examprep.entities.Question q = com.examprep.entities.Question.builder()
                .questionId(20L).questionType("SINGLE_CHOICE").content("What is JVM?")
                .aiExplanation("Runs bytecode").build();
        com.examprep.entities.AttemptAnswer ans = com.examprep.entities.AttemptAnswer.builder()
                .attemptAnswerId(1L).attempt(attempt).question(q)
                .displaySnapshot("{\"content\":\"What is JVM?\",\"options\":[{\"optionId\":1,\"optionText\":\"Java Virtual Machine\"}]}")
                .keySnapshot("{\"correctOptionIds\":[1]}").build();

        when(deckRepository.findForUpdate(1L)).thenReturn(Optional.of(deck));
        when(attemptRepository.findWithExamById(50L)).thenReturn(Optional.of(attempt));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(true);
        when(answerRepository.findWithQuestionByAttemptId(50L)).thenReturn(List.of(ans));
        when(cardRepository.findFirstByDeckDeckIdAndSourceQuestionId(1L, 20L)).thenReturn(Optional.empty());
        when(cardRepository.maxPosition(1L)).thenReturn(0);
        when(cardRepository.saveAndFlush(any(Flashcard.class))).thenAnswer(inv -> {
            Flashcard f = inv.getArgument(0);
            f.setCardId(99L);
            return f;
        });

        StudentDeckDtos.CardFromQuestionView res = service.cardFromQuestion(
                100L, 1L, new StudentDeckDtos.FromQuestion(20L, 50L));
        assertEquals(99L, res.cardId());
        assertEquals("What is JVM?", res.frontText());
        assertTrue(res.backText().contains("Java Virtual Machine"));
    }

    @Test
    @DisplayName("[Normal] exportDeckPdf - renders PDF bytes for owned deck")
    void exportDeckPdf_whenOwned_shouldReturnRenderedPdf() {
        User owner = User.builder().userId(100L).fullName("Student").build();
        Deck deck = Deck.builder().deckId(1L).user(owner).title("Java").mode("FLASHCARD")
                .visibility(Deck.VISIBILITY_PRIVATE).build();
        Flashcard c1 = Flashcard.builder().cardId(10L).deck(deck).frontText("Q1").backText("A1").position(0).build();

        when(deckRepository.findDetail(1L)).thenReturn(Optional.of(deck));
        when(cardRepository.findByDeckDeckIdOrderByPositionAscCardIdAsc(1L)).thenReturn(List.of(c1));
        var expected = new com.examprep.util.FlashcardPdfWriter.RenderedPdf(new byte[]{1, 2, 3}, "java.pdf");
        when(pdfWriter.write(any(com.examprep.util.FlashcardPdfWriter.DeckData.class))).thenReturn(expected);
        assertEquals(expected, service.exportDeckPdf(100L, 1L));
    }

    @Test
    @DisplayName("[Abnormal] exportDeckPdf - rejects an empty deck with 422")
    void exportDeckPdf_whenEmpty_shouldThrowUnprocessable() {
        User owner = User.builder().userId(100L).fullName("Student").build();
        Deck deck = Deck.builder().deckId(1L).user(owner).title("Empty").mode("FLASHCARD")
                .visibility(Deck.VISIBILITY_PRIVATE).build();
        when(deckRepository.findDetail(1L)).thenReturn(Optional.of(deck));
        when(cardRepository.findByDeckDeckIdOrderByPositionAscCardIdAsc(1L)).thenReturn(List.of());
        com.examprep.exceptions.BaseException ex = assertThrows(com.examprep.exceptions.BaseException.class,
                () -> service.exportDeckPdf(100L, 1L));
        assertTrue(ex.getMessage().contains("Add at least one card"));
        verifyNoInteractions(pdfWriter);
    }

    @Test
    @DisplayName("[Abnormal] copyDeck & addCard - rejects duplicate personal deck title (DEF-044) and missing card face")
    void copyDeckAndAddCard_whenDuplicateTitleOrMissingFace_shouldThrow() {
        User owner = User.builder().userId(100L).fullName("Student").build();
        Deck deck = Deck.builder().deckId(1L).user(owner).title("Java").mode("FLASHCARD")
                .isPublic(true).visibility(Deck.VISIBILITY_PUBLIC).build();
        when(deckRepository.findDetail(1L)).thenReturn(Optional.of(deck));
        when(deckRepository.countByOwnerWithoutCourseAndTitle(100L, "My Java Deck", -1L)).thenReturn(1L);
        assertThrows(com.examprep.exceptions.BaseException.class, () -> service.copyDeck(
                100L, 1L, new StudentDeckDtos.CopyDeckRequest("My Java Deck")));

        assertThrows(com.examprep.exceptions.BaseException.class, () -> service.addCard(
                100L, 1L, new StudentDeckDtos.CardWrite("Front only", "   ", null, null, null, null)));
    }

    @Test
    @DisplayName("[Normal/Abnormal] moderateHideDeck - hides community deck, revokes peer access, and blocks re-publish (ST-BF07-07)")
    void moderateHideDeck_shouldHideRevokePeerAccessAndBlockRepublish() {
        User admin = User.builder().userId(1L).fullName("Admin").roleName(User.ROLE_ADMIN).build();
        User owner = User.builder().userId(100L).fullName("Student 1").roleName(User.ROLE_STUDENT).build();
        Deck deck = Deck.builder()
                .deckId(7L)
                .user(owner)
                .title("[ST3] Community Deck")
                .mode("FLASHCARD")
                .isPublic(true)
                .visibility(Deck.VISIBILITY_PUBLIC)
                .reviewStatus("APPROVED")
                .build();

        when(userRepository.findById(1L)).thenReturn(Optional.of(admin));
        when(deckRepository.findForUpdate(7L)).thenReturn(Optional.of(deck));
        when(cardRepository.countByDeckDeckId(7L)).thenReturn(1L);

        var hidden = service.moderateHideDeck(7L, "Inappropriate content", 1L);
        assertEquals(Deck.VISIBILITY_PRIVATE, hidden.getVisibility());
        assertEquals("REJECTED", hidden.getReviewStatus());
        assertEquals("Inappropriate content", hidden.getReviewNote());
        assertFalse(Boolean.TRUE.equals(deck.getIsPublic()));

        // Peer access via direct link is revoked
        when(deckRepository.findDetail(7L)).thenReturn(Optional.of(deck));
        assertThrows(com.examprep.exceptions.ForbiddenException.class, () -> service.readableDeck(200L, 7L));

        // Owner cannot re-publish moderated deck
        com.examprep.exceptions.BaseException ex = assertThrows(
                com.examprep.exceptions.BaseException.class,
                () -> service.requestPublish(100L, 7L));
        assertTrue(ex.getMessage().toLowerCase().contains("hidden"));
    }
}
