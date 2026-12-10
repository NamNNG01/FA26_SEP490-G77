package com.examprep.services;

import com.examprep.dto.CardResponse;
import com.examprep.dto.DeckRequests;
import com.examprep.dto.DeckResponse;
import com.examprep.dto.PageResponse;
import com.examprep.entities.Course;
import com.examprep.entities.Deck;
import com.examprep.entities.Flashcard;
import com.examprep.entities.User;
import com.examprep.exceptions.BadRequestException;
import com.examprep.exceptions.BaseException;
import com.examprep.exceptions.ResourceConflictException;
import com.examprep.exceptions.ResourceNotFoundException;
import com.examprep.repositories.*;
import com.examprep.security.UserPrincipal;
import com.examprep.util.FlashcardPdfWriter;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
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
@DisplayName("DeckServiceImpl Unit Tests")
class DeckServiceTest {

    @Mock
    private DeckRepository deckRepository;
    @Mock
    private FlashcardRepository flashcardRepository;
    @Mock
    private UserCardProgressRepository progressRepository;
    @Mock
    private CourseRepository courseRepository;
    @Mock
    private CourseManagerRepository assignmentRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private ModuleRepository moduleRepository;
    @Mock
    private FlashcardPdfWriter pdfWriter;

    private ObjectMapper objectMapper;
    private Validator validator;
    private DeckServiceImpl deckService;
    private UserPrincipal managerUser;
    private User managerEntity;
    private Course course;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        validator = Validation.buildDefaultValidatorFactory().getValidator();
        deckService = new DeckServiceImpl(
                deckRepository, flashcardRepository, progressRepository,
                courseRepository, assignmentRepository, userRepository,
                moduleRepository, pdfWriter, objectMapper, validator
        );
        managerUser = UserPrincipal.builder().id(10L).role(User.ROLE_COURSE_MANAGER).build();
        managerEntity = User.builder().userId(10L).fullName("Manager").roleName(User.ROLE_COURSE_MANAGER).build();
        course = Course.builder().courseId(1L).title("Java").manager(managerEntity).build();
    }

    @Test
    @DisplayName("[Normal] list & listCommunity - returns paginated decks")
    void listAndListCommunity_whenDecksExist_shouldReturnMappedPages() {
        // Arrange
        Deck deck = Deck.builder().deckId(1L).user(managerEntity).title("Java Deck").isPublic(true).build();
        when(deckRepository.findManagedDecks(eq(10L), isNull(), isNull(), isNull(), anyString(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(deck)));
        when(deckRepository.findCommunityDecks(eq(""), anyString(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(deck)));
        when(flashcardRepository.countByDecks(List.of(1L))).thenReturn(List.of());

        // Act
        PageResponse<DeckResponse> managed = deckService.list(managerUser, "java", null, null, null, 0, 20);
        PageResponse<DeckResponse> community = deckService.listCommunity(managerUser, "java", 0, 20);

        // Assert
        assertEquals(1, managed.getContent().size());
        assertEquals("Java Deck", managed.getContent().get(0).title());
        assertEquals(1, community.getContent().size());
    }

    @Test
    @DisplayName("[Boundary] list - throws BadRequestException when page < 0 or size > 100")
    void list_whenInvalidPagination_shouldThrowBadRequest() {
        // Act & Assert
        assertThrows(BadRequestException.class, () -> deckService.list(managerUser, null, null, null, null, -1, 10));
        assertThrows(BadRequestException.class, () -> deckService.list(managerUser, null, null, null, null, 0, 101));
    }

    @Test
    @DisplayName("[Normal] create, update, detail, exportPdf, delete - full deck lifecycle")
    void deckLifecycle_whenOwnerActs_shouldSucceed() {
        // Arrange
        Deck deck = Deck.builder().deckId(1L).user(managerEntity).course(course).title("Deck 1").isPublic(true).mode("FLASHCARD").build();
        Flashcard card = Flashcard.builder().cardId(11L).deck(deck).frontText("Q").backText("A").position(1).build();

        when(courseRepository.findForUpdate(1L)).thenReturn(Optional.of(course));
        when(userRepository.findById(10L)).thenReturn(Optional.of(managerEntity));
        when(deckRepository.countByCourseAndTitle(eq(1L), anyString(), anyLong())).thenReturn(0L);
        when(deckRepository.saveAndFlush(any(Deck.class))).thenReturn(deck);
        when(deckRepository.findDetail(1L)).thenReturn(Optional.of(deck));
        when(deckRepository.findForUpdate(1L)).thenReturn(Optional.of(deck));
        when(flashcardRepository.findByDeckDeckIdOrderByCardIdAsc(1L)).thenReturn(List.of(card));
        when(flashcardRepository.findByDeckDeckIdOrderByPositionAscCardIdAsc(1L)).thenReturn(List.of(card));
        when(progressRepository.findByUserUserIdAndCardDeckDeckId(10L, 1L)).thenReturn(List.of());
        when(pdfWriter.write(any())).thenReturn(new FlashcardPdfWriter.RenderedPdf(new byte[]{1, 2, 3}, "deck.pdf"));

        // Act
        DeckResponse created = deckService.create(managerUser, new DeckRequests.Create("Deck 1", 1L, true, "Desc", null));
        DeckResponse detail = deckService.detail(managerUser, 1L);
        DeckResponse updated = deckService.update(managerUser, 1L, new DeckRequests.Update("Deck 1 v2", null, false, "New", 0L));
        FlashcardPdfWriter.RenderedPdf pdf = deckService.exportPdf(managerUser, 1L);
        deckService.delete(managerUser, 1L);

        // Assert
        assertEquals("Deck 1", created.title());
        assertEquals(1L, detail.deckId());
        assertEquals("Deck 1 v2", updated.title());
        assertNotNull(pdf);
        verify(progressRepository, times(1)).deleteByDeck(1L);
        verify(flashcardRepository, times(1)).deleteByDeck(1L);
        verify(deckRepository, times(1)).delete(deck);
    }

    @Test
    @DisplayName("[Abnormal] create - throws ResourceConflictException when deck title already exists")
    void create_whenDuplicateTitle_shouldThrowConflict() {
        // Arrange
        when(userRepository.findById(10L)).thenReturn(Optional.of(managerEntity));
        when(deckRepository.countByOwnerWithoutCourseAndTitle(10L, "Dup", -1L)).thenReturn(1L);

        // Act & Assert
        assertThrows(ResourceConflictException.class,
                () -> deckService.create(managerUser, new DeckRequests.Create("Dup", null, false, null, null)));
    }

    @Test
    @DisplayName("[Normal] addCard, updateCard, deleteCard - manages flashcards and validates faces")
    void cardCrud_whenValidAndInvalid_shouldManageOrRejectEmptyFace() throws Exception {
        // Arrange
        Deck deck = Deck.builder().deckId(1L).user(managerEntity).course(course).title("Deck 1").build();
        Flashcard card = Flashcard.builder().cardId(11L).deck(deck).frontText("Front").backText("Back").build();
        when(deckRepository.findForUpdate(1L)).thenReturn(Optional.of(deck));
        when(flashcardRepository.save(any(Flashcard.class))).thenReturn(card);
        when(flashcardRepository.findDetail(11L)).thenReturn(Optional.of(card));

        // Act
        CardResponse added = deckService.addCard(managerUser, 1L, new DeckRequests.CardCreate("Front", "Back", null, null));
        CardResponse updated = deckService.updateCard(managerUser, 11L, objectMapper.readTree("{\"frontText\":\"New Front\"}"));
        deckService.deleteCard(managerUser, 11L);

        // Assert
        assertEquals("Front", added.getFrontText());
        assertEquals("New Front", updated.getFrontText());
        verify(progressRepository, times(1)).deleteByCard(11L);
        verify(flashcardRepository, times(1)).delete(card);

        // Empty face rejected
        assertThrows(BadRequestException.class,
                () -> deckService.addCard(managerUser, 1L, new DeckRequests.CardCreate("  ", "Back", null, null)));
    }

    @Test
    @DisplayName("[Abnormal] copyToCourse - throws FORBIDDEN when copying another user's private deck")
    void copyToCourse_whenPrivateForeignDeck_shouldThrowForbidden() {
        // Arrange
        User otherUser = User.builder().userId(99L).build();
        Deck privateDeck = Deck.builder()
                .deckId(5L)
                .user(otherUser)
                .visibility(Deck.VISIBILITY_PRIVATE)
                .build();
        when(deckRepository.findDetail(5L)).thenReturn(Optional.of(privateDeck));
        DeckRequests.CopyToCourse request = new DeckRequests.CopyToCourse(1L, null, "Copy");

        // Act
        BaseException ex = assertThrows(BaseException.class, () -> deckService.copyToCourse(managerUser, 5L, request));

        // Assert
        assertEquals("FORBIDDEN", ex.getResponseCode().getCode());
    }

    @Test
    @DisplayName("[Normal] copyToCourse - clones public deck and its flashcards into target course")
    void copyToCourse_whenPublicDeck_shouldCopyDeckAndCards() {
        // Arrange
        User otherUser = User.builder().userId(99L).build();
        Deck sourceDeck = Deck.builder()
                .deckId(5L)
                .user(otherUser)
                .title("Public Deck")
                .description("Desc")
                .visibility(Deck.VISIBILITY_PUBLIC)
                .mode("FLASHCARD")
                .build();
        Flashcard card1 = Flashcard.builder().cardId(11L).frontText("F1").backText("B1").position(1).build();

        when(deckRepository.findDetail(5L)).thenReturn(Optional.of(sourceDeck));
        when(courseRepository.findForUpdate(1L)).thenReturn(Optional.of(course));
        when(userRepository.findById(10L)).thenReturn(Optional.of(managerEntity));
        when(deckRepository.countByCourseAndTitle(1L, "Copied", -1L)).thenReturn(0L);
        when(deckRepository.saveAndFlush(any(Deck.class))).thenAnswer(inv -> {
            Deck d = inv.getArgument(0);
            d.setDeckId(20L);
            return d;
        });
        when(flashcardRepository.findByDeckDeckIdOrderByPositionAscCardIdAsc(5L)).thenReturn(List.of(card1));
        when(flashcardRepository.findByDeckDeckIdOrderByCardIdAsc(20L)).thenReturn(List.of(card1));

        DeckRequests.CopyToCourse request = new DeckRequests.CopyToCourse(1L, null, "Copied");

        // Act
        DeckResponse response = deckService.copyToCourse(managerUser, 5L, request);

        // Assert
        assertEquals(20L, response.deckId());
        assertEquals("Copied", response.title());
        verify(flashcardRepository, times(1)).saveAllAndFlush(anyList());
    }

    @Test
    @DisplayName("[Abnormal] detail - throws ResourceNotFoundException when deck does not exist")
    void detail_whenDeckNotFound_shouldThrowResourceNotFound() {
        // Arrange
        when(deckRepository.findDetail(404L)).thenReturn(Optional.empty());

        // Act & Assert
        assertThrows(ResourceNotFoundException.class, () -> deckService.detail(managerUser, 404L));
    }

    @Test
    @DisplayName("[Abnormal] addCard - rejects flashcard when frontText exceeds max length (DEF-064)")
    void addCard_whenFrontExceedsMaxLength_shouldThrow() {
        String tooLong = "A".repeat(1001);
        assertThrows(com.examprep.exceptions.BaseException.class, () -> deckService.addCard(
                managerUser, 1L, new DeckRequests.CardCreate(tooLong, "Back", null, null)));
    }
}
