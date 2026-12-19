package com.examprep.services.student;

import com.examprep.dto.IdCount;
import com.examprep.dto.discussion.DiscussionManagerDtos;
import com.examprep.dto.student.StudentDeckDtos;
import com.examprep.dto.PageResponse;
import com.examprep.dto.ResponseCode;
import com.examprep.dto.student.StudentDeckDtos.*;
import com.examprep.entities.*;
import com.examprep.exceptions.BadRequestException;
import com.examprep.exceptions.BaseException;
import com.examprep.exceptions.ForbiddenException;
import com.examprep.exceptions.ResourceConflictException;
import com.examprep.exceptions.ResourceNotFoundException;
import com.examprep.repositories.*;
import com.examprep.util.attempt.AnswerText;
import com.examprep.util.FlashcardPdfWriter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Personal decks and cards (FC-01..06, FC-10, FC-12..15). A personal deck is one whose owner is the student;
 * course decks (owned by a manager) are read-only for students.
 */
@Service
@RequiredArgsConstructor
@Transactional
public class StudentDeckService {
    public static final Set<String> CODE_LANGUAGES = Set.of("JAVA", "PYTHON", "C", "CPP");
    private static final String REVIEW_PENDING = "PENDING_REVIEW";
    private static final String REVIEW_APPROVED = "APPROVED";
    private static final String REVIEW_REJECTED = "REJECTED";

    private final DeckRepository decks;
    private final FlashcardRepository cards;
    private final UserCardProgressRepository progress;
    private final CourseRepository courses;
    private final EnrollmentRepository enrollments;
    private final UserRepository users;
    private final ModuleRepository modules;
    private final ExamAttemptRepository attempts;
    private final AttemptAnswerRepository answers;
    private final ObjectMapper json;
    private final FlashcardPdfWriter pdfWriter;
    private final jakarta.validation.Validator validator;
    private final DeckBookmarkRepository bookmarks;

    // ------------------------------------------------------------------ FC-01..03

    public DeckView create(Long userId, DeckCreate request) {
        Course course = request.courseId() == null ? null : enrolledCourse(userId, request.courseId());
        com.examprep.entities.Module module = deckModule(course, request.moduleId());
        Deck deck = decks.saveAndFlush(Deck.builder().user(users.getReferenceById(userId)).course(course).module(module)
                .title(request.title().strip()).description(optionalText(request.description())).mode(request.mode())
                .isPublic(false).build());
        return view(deck, 0);
    }

    public DeckView update(Long userId, Long deckId, DeckUpdate request) {
        Deck deck = editableDeck(userId, deckId);
        long count = cards.countByDeckDeckId(deckId);
        if (request.mode() != null && !request.mode().equals(deck.getMode()) && count > 0) {
            throw new ResourceConflictException("A deck with cards cannot change its mode.");
        }
        Course destination = request.courseId() == null ? null : enrolledCourse(userId, request.courseId());
        Course effectiveCourse = destination != null ? destination : deck.getCourse();
        boolean courseChanged = request.courseId() != null && (deck.getCourse() == null
                || !java.util.Objects.equals(deck.getCourse().getCourseId(), request.courseId()));
        if (request.courseId() != null) deck.setCourse(destination);
        if (request.title() != null) deck.setTitle(request.title().strip());
        if (request.description() != null) deck.setDescription(optionalText(request.description()));
        if (request.mode() != null) deck.setMode(request.mode());
        if (request.moduleId() != null) {
            deck.setModule(request.moduleId() == 0 ? null : deckModule(effectiveCourse, request.moduleId()));
        } else if (courseChanged && deck.getModule() != null) {
            deck.setModule(null);
        }
        decks.flush();
        return view(deck, count);
    }

    private com.examprep.entities.Module deckModule(Course course, Long moduleId) {
        if (moduleId == null || moduleId == 0) return null;
        if (course == null) throw new BadRequestException("A deck with a module must belong to a course.");
        com.examprep.entities.Module module = modules.findById(moduleId).orElseThrow(() -> new ResourceNotFoundException("Module not found."));
        if (!module.getCourse().getCourseId().equals(course.getCourseId()) || module.isHidden()) {
            throw new BadRequestException("Module must be a visible module of the selected course.");
        }
        return module;
    }

    /** A public deck may not be deleted until it is made private first. */
    public void delete(Long userId, Long deckId) {
        Deck deck = ownedDeck(userId, deckId);
        if (Deck.VISIBILITY_PUBLIC.equals(deck.getVisibility())) throw locked();
        progress.deleteByDeck(deckId);
        cards.deleteByDeck(deckId);
        decks.delete(deck);
        decks.flush();
    }

    // ------------------------------------------------------------------ FC-13

    @Transactional(readOnly = true)
    public PageResponse<DeckListItem> list(Long userId, String scope, Long courseId, String search, String mode, int page, int size) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new BadRequestException("Page must be nonnegative and size must be 1-100.");
        }
        String modeFilter = mode == null ? "" : mode.strip();
        if (!modeFilter.isEmpty() && !modeFilter.matches(StudentDeckDtos.MODES)) throw new BadRequestException("mode must be one of " + StudentDeckDtos.MODES + ".");
        String text = search == null ? "" : search.strip().toLowerCase(Locale.ROOT);
        String pattern = "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        PageRequest pageable = PageRequest.of(page, size);
        Page<Deck> result = switch (scope == null ? "" : scope) {
            case "MINE" -> decks.findOwnedDecks(userId, modeFilter, pattern, pageable);
            case "COURSE" -> {
                if (courseId != null) enrolledCourse(userId, courseId);
                yield decks.findEnrolledCourseDecks(userId, courseId, modeFilter, pattern, pageable);
            }
            case "BOOKMARKED" -> decks.findBookmarkedDecks(userId, modeFilter, pattern, pageable);
            case "COMMUNITY" -> decks.findCommunityDecks(modeFilter, pattern, pageable);
            default -> throw new BadRequestException("scope must be MINE, COURSE, BOOKMARKED, or COMMUNITY.");
        };
        List<Long> ids = result.getContent().stream().map(Deck::getDeckId).toList();
        if (ids.isEmpty()) return PageResponse.of(result, List.of());
        Map<Long, Long> cardCounts = byDeck(cards.countByDecks(ids));
        Map<Long, Long> known = byDeck(progress.countKnownByDecks(userId, ids));
        Map<Long, Long> starred = byDeck(progress.countStarredByDecks(userId, ids));
        return PageResponse.of(result, result.getContent().stream().map(d -> new DeckListItem(d.getDeckId(), d.getTitle(),
                d.getDescription(), d.getMode(), d.getCourse() == null ? null : d.getCourse().getCourseId(),
                d.getCourse() == null ? null : d.getCourse().getTitle(), d.getUser().getUserId(), d.getUser().getFullName(),
                cardCounts.getOrDefault(d.getDeckId(), 0L), known.getOrDefault(d.getDeckId(), 0L),
                starred.getOrDefault(d.getDeckId(), 0L), d.getVisibility(), d.getReviewStatus(), d.getCreatedAt(),
                d.getModule() == null ? null : d.getModule().getModuleId(),
                d.getModule() == null ? null : d.getModule().getTitle())).toList());
    }

    private static Map<Long, Long> byDeck(List<IdCount> counts) {
        return counts.stream().collect(Collectors.toMap(IdCount::id, IdCount::total));
    }

    // ------------------------------------------------------------------ PDF export

    /**
     * Any readable deck (owner, approved public student deck, or an actively enrolled course deck) as a
     * downloadable PDF, checked via {@link #readableDeck} — a plain read, since the FOR UPDATE lock in
     * {@link #ownedDeck} is not allowed inside a read-only transaction.
     */
    @Transactional(readOnly = true)
    public FlashcardPdfWriter.RenderedPdf exportDeckPdf(Long userId, Long deckId) {
        Deck deck = readableDeck(userId, deckId);
        List<Flashcard> content = cards.findByDeckDeckIdOrderByPositionAscCardIdAsc(deckId);
        if (content.isEmpty()) {
            throw coded(ResponseCode.UNPROCESSABLE_VALIDATION_ERROR, "EMPTY_DECK",
                    "Add at least one card before exporting this deck.");
        }
        return pdfWriter.write(new FlashcardPdfWriter.DeckData(deck.getTitle(),
                deck.getCourse() == null ? null : deck.getCourse().getTitle(), deck.getUser().getFullName(),
                deck.getMode(), deck.getVisibility(), deck.getDescription(),
                content.stream().map(c -> new FlashcardPdfWriter.CardData(c.getFrontText(), c.getBackText(),
                        c.getCodeLanguage(), c.getCodeBody())).toList()));
    }

    // ------------------------------------------------------------------ FC-14

    @Transactional(readOnly = true)
    public DeckDetail detail(Long userId, Long deckId) {
        Deck deck = readableDeck(userId, deckId);
        boolean owner = deck.getUser().getUserId().equals(userId);
        List<Long> id = List.of(deckId);
        boolean isBookmarked = bookmarks.existsByDeck_DeckIdAndUser_UserId(deckId, userId);
        return new DeckDetail(deck.getDeckId(), deck.getTitle(), deck.getDescription(), deck.getMode(),
                deck.getCourse() == null ? null : deck.getCourse().getCourseId(),
                deck.getCourse() == null ? null : deck.getCourse().getTitle(), deck.getUser().getUserId(),
                deck.getUser().getFullName(), owner, cards.countByDeckDeckId(deckId),
                byDeck(progress.countKnownByDecks(userId, id)).getOrDefault(deckId, 0L),
                byDeck(progress.countStarredByDecks(userId, id)).getOrDefault(deckId, 0L), deck.getVisibility(),
                deck.getReviewStatus(), owner ? deck.getReviewNote() : null, deck.getSubmittedAt(), deck.getCreatedAt(),
                deck.getModule() == null ? null : deck.getModule().getModuleId(),
                deck.getModule() == null ? null : deck.getModule().getTitle(), isBookmarked);
    }

    // ------------------------------------------------------------------ FC-04..06

    public CardView addCard(Long userId, Long deckId, CardWrite request) {
        Deck deck = editableDeck(userId, deckId);
        Flashcard card = Flashcard.builder().deck(deck).position(cards.maxPosition(deckId) + 1).build();
        apply(card, deck.getMode(), request);
        return cardView(cards.saveAndFlush(card));
    }

    public CardView updateCard(Long userId, Long cardId, com.fasterxml.jackson.databind.JsonNode rawRequest) {
        Flashcard card = ownedCard(userId, cardId);
        CardWrite request = treeToValue(rawRequest, CardWrite.class);
        // The body is read as JsonNode (to tell an absent field from null), so @Valid no longer runs on it.
        validator.validate(request).stream().findFirst().ifPresent(v -> {
            throw new BadRequestException(v.getPropertyPath() + " " + v.getMessage());
        });
        String front = rawRequest.has("frontText") ? optionalText(request.frontText()) : optionalText(card.getFrontText());
        String back = rawRequest.has("backText") ? optionalText(request.backText()) : optionalText(card.getBackText());
        String frontImg = rawRequest.has("frontImageUrl") ? optionalText(request.frontImageUrl()) : card.getFrontImageUrl();
        String backImg = rawRequest.has("backImageUrl") ? optionalText(request.backImageUrl()) : card.getBackImageUrl();
        String code = rawRequest.has("codeBody") ? (request.codeBody() == null || request.codeBody().isBlank() ? null : request.codeBody()) : card.getCodeBody();
        String language = rawRequest.has("codeLanguage") ? optionalText(request.codeLanguage()) : card.getCodeLanguage();
        if (language != null) language = language.toUpperCase(Locale.ROOT);

        String mode = card.getDeck().getMode();
        switch (mode) {
            case "CODE_SNIPPET" -> {
                require(front, "frontText");
                require(code, "codeBody");
                require(language, "codeLanguage");
            }
            case "CODE_OUTPUT" -> {
                require(code, "codeBody");
                require(back, "backText");
            }
            default -> {
                if (front == null && frontImg == null) {
                    throw new BadRequestException("frontText or frontImageUrl is required for this deck mode.");
                }
                if (back == null && backImg == null) {
                    throw new BadRequestException("backText or backImageUrl is required for this deck mode.");
                }
            }
        }
        if (language != null && !CODE_LANGUAGES.contains(language)) {
            throw new BadRequestException("codeLanguage must be one of JAVA, PYTHON, C, CPP.");
        }
        card.setFrontText(front == null ? "" : front);
        card.setBackText(back == null ? "" : back);
        card.setFrontImageUrl(frontImg);
        card.setBackImageUrl(backImg);
        card.setCodeBody(code);
        card.setCodeLanguage(language);
        cards.flush();
        return cardView(card);
    }

    private CardWrite treeToValue(com.fasterxml.jackson.databind.JsonNode node, Class<CardWrite> clazz) {
        try {
            return json.treeToValue(node, clazz);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new BadRequestException("Invalid request body.");
        }
    }

    public void deleteCard(Long userId, Long cardId) {
        Flashcard card = ownedCard(userId, cardId);
        progress.deleteByCard(cardId);
        cards.delete(card);
        cards.flush();
    }

    // ------------------------------------------------------------------ FC-10

    public PublishRequestView requestPublish(Long userId, Long deckId) {
        Deck deck = ownedDeck(userId, deckId);
        if (REVIEW_REJECTED.equals(deck.getReviewStatus())) {
            throw coded(ResponseCode.FORBIDDEN, "MODERATION_BLOCKED",
                    "This deck was hidden by an administrator and cannot be re-published.");
        }
        if (Deck.VISIBILITY_PUBLIC.equals(deck.getVisibility())) {
            throw coded(ResponseCode.CONFLICT, "ALREADY_PUBLIC", "The deck is already public.");
        }
        if (cards.countByDeckDeckId(deckId) == 0) {
            throw new BaseException(ResponseCode.UNPROCESSABLE_VALIDATION_ERROR, "Add at least one card before publishing.");
        }
        deck.setIsPublic(true);
        deck.setVisibility(Deck.VISIBILITY_PUBLIC);
        deck.setReviewStatus(REVIEW_APPROVED);
        deck.setReviewNote(null);
        deck.setSubmittedAt(Instant.now());
        decks.flush();
        return new PublishRequestView(deck.getDeckId(), deck.getVisibility(), deck.getReviewStatus(), deck.getSubmittedAt());
    }

    // ------------------------------------------------------------------ Admin Community Deck Moderation

    @Transactional(readOnly = true)
    public PageResponse<DiscussionManagerDtos.CommunityDeckItemDto> listAdminCommunityDecks(
            Long adminId, String status, String search, int page, int size) {
        requireAdmin(adminId);
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new BadRequestException("Page must be nonnegative and size must be 1-100.");
        }
        String normalizedStatus = (status == null || status.isBlank()) ? "PUBLIC" : status.strip().toUpperCase(Locale.ROOT);
        if (!Set.of("PUBLIC", "HIDDEN", "ALL").contains(normalizedStatus)) {
            throw new BadRequestException("status must be PUBLIC, HIDDEN, or ALL.");
        }
        String text = search == null ? "" : search.strip().toLowerCase(Locale.ROOT);
        String pattern = "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        Page<Deck> result = decks.findAdminCommunityDecks(normalizedStatus, pattern, PageRequest.of(page, size));
        List<Long> ids = result.getContent().stream().map(Deck::getDeckId).toList();
        if (ids.isEmpty()) return PageResponse.of(result, List.of());
        Map<Long, Long> cardCounts = byDeck(cards.countByDecks(ids));
        return PageResponse.of(result, result.getContent().stream()
                .map(d -> toCommunityDeckItem(d, cardCounts.getOrDefault(d.getDeckId(), 0L)))
                .toList());
    }

    /** Admin hides a violating community deck, revoking peer access and blocking owner re-publishing. */
    public DiscussionManagerDtos.CommunityDeckItemDto moderateHideDeck(Long deckId, String reason, Long adminId) {
        requireAdmin(adminId);
        if (reason == null || reason.isBlank()) {
            throw new BadRequestException("Moderation reason is required.");
        }
        Deck deck = decks.findForUpdate(deckId)
                .orElseThrow(() -> new ResourceNotFoundException("Deck not found."));
        if (!User.ROLE_STUDENT.equals(deck.getUser().getRoleName())) {
            throw new BadRequestException("Only student community decks can be moderated here.");
        }
        if (REVIEW_REJECTED.equals(deck.getReviewStatus()) && Deck.VISIBILITY_PRIVATE.equals(deck.getVisibility())) {
            throw new ResourceConflictException("This deck is already hidden by moderation.");
        }
        deck.setIsPublic(false);
        deck.setVisibility(Deck.VISIBILITY_PRIVATE);
        deck.setReviewStatus(REVIEW_REJECTED);
        deck.setReviewNote(reason.trim());
        deck.setSubmittedAt(null);
        decks.flush();
        long count = cards.countByDeckDeckId(deckId);
        return toCommunityDeckItem(deck, count);
    }

    private void requireAdmin(Long adminId) {
        if (adminId == null) {
            throw new ForbiddenException("Authentication required");
        }
        User user = users.findById(adminId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        if (!User.ROLE_ADMIN.equals(user.getRoleName())) {
            throw new ForbiddenException("Admin access required");
        }
    }

    private static DiscussionManagerDtos.CommunityDeckItemDto toCommunityDeckItem(Deck d, long cardCount) {
        return DiscussionManagerDtos.CommunityDeckItemDto.builder()
                .deckId(d.getDeckId())
                .title(d.getTitle())
                .description(d.getDescription())
                .mode(d.getMode())
                .visibility(d.getVisibility())
                .reviewStatus(d.getReviewStatus())
                .reviewNote(d.getReviewNote())
                .cardCount(cardCount)
                .ownerId(d.getUser().getUserId())
                .ownerName(d.getUser().getFullName())
                .courseId(d.getCourse() == null ? null : d.getCourse().getCourseId())
                .courseTitle(d.getCourse() == null ? null : d.getCourse().getTitle())
                .submittedAt(d.getSubmittedAt())
                .updatedAt(d.getUpdatedAt())
                .build();
    }

    // ------------------------------------------------------------------ FC-15

    /** Unpublishes a public community deck back to private so the owner can edit or hide it. */
    public PublishRequestView withdrawReview(Long userId, Long deckId) {
        Deck deck = ownedDeck(userId, deckId);
        if (!Deck.VISIBILITY_PUBLIC.equals(deck.getVisibility()) && !REVIEW_PENDING.equals(deck.getReviewStatus())) {
            throw coded(ResponseCode.CONFLICT, "NOT_PUBLIC", "The deck is not currently public.");
        }
        deck.setReviewStatus("NONE");
        deck.setReviewNote(null);
        deck.setIsPublic(false);
        deck.setVisibility(Deck.VISIBILITY_PRIVATE);
        deck.setSubmittedAt(null);
        decks.flush();
        return new PublishRequestView(deck.getDeckId(), deck.getVisibility(), deck.getReviewStatus(), deck.getSubmittedAt());
    }

    // ------------------------------------------------------------------ FC-12

    public CardFromQuestionView cardFromQuestion(Long userId, Long deckId, FromQuestion request) {
        Deck deck = editableDeck(userId, deckId);
        if (!"FLASHCARD".equals(deck.getMode())) {
            throw new BaseException(ResponseCode.UNPROCESSABLE_VALIDATION_ERROR, "Questions can only be saved to FLASHCARD decks.");
        }
        ExamAttempt attempt = attempts.findWithExamById(request.attemptId())
                .filter(a -> a.getUser().getUserId().equals(userId))
                .orElseThrow(() -> new ResourceNotFoundException("Attempt not found."));
        if (!Set.of("SUBMITTED", "COMPLETED").contains(attempt.getStatus())) {
            throw coded(ResponseCode.ATTEMPT_NOT_SUBMITTED, "ATTEMPT_NOT_SUBMITTED", "Submit the attempt first.");
        }
        // A material quiz of no course: the attempt being the student's own is enough.
        Long courseId = attempt.getExam().getCourse() == null ? null : attempt.getExam().getCourse().getCourseId();
        if (courseId != null && !enrollments.existsByCourse_CourseIdAndUser_UserIdAndStatus(courseId, userId, Enrollment.STATUS_ACTIVE)) {
            throw new ForbiddenException("You are not enrolled in this course.");
        }
        AttemptAnswer answer = answers.findWithQuestionByAttemptId(attempt.getAttemptId()).stream()
                .filter(a -> a.getQuestion().getQuestionId().equals(request.questionId())).findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("The question is not part of this attempt."));
        cards.findFirstByDeckDeckIdAndSourceQuestionId(deckId, request.questionId()).ifPresent(existing -> {
            throw new BaseException(ResponseCode.CONFLICT, "This question is already in the deck.",
                    Map.of("code", "ALREADY_EXISTS", "cardId", existing.getCardId()));
        });
        Question question = answer.getQuestion();
        JsonNode display = tree(answer.getDisplaySnapshot());
        String front = display.path("content").asText(question.getContent());
        String back = backText(question, answer, display);
        if (back == null || back.isBlank()) {
            throw new BaseException(ResponseCode.UNPROCESSABLE_VALIDATION_ERROR, "This question has no answer text to save yet.");
        }
        Flashcard card = cards.saveAndFlush(Flashcard.builder().deck(deck).frontText(front).backText(back)
                .position(cards.maxPosition(deckId) + 1).sourceQuestionId(question.getQuestionId())
                .sourceAttemptId(attempt.getAttemptId()).build());
        return new CardFromQuestionView(card.getCardId(), deckId, front, back, card.getPosition(),
                card.getSourceQuestionId(), card.getSourceAttemptId(), card.getFrontImageUrl(), card.getBackImageUrl());
    }

    /** Spec 14.12: choice/keyed types give the correct answer (+ explanation); essays give AI feedback or the sample answer, never the rubric. */
    private String backText(Question question, AttemptAnswer answer, JsonNode display) {
        JsonNode key = tree(answer.getKeySnapshot());
        if (Set.of("ESSAY", "DIAGRAM", "DIAGRAM_ESSAY").contains(question.getQuestionType())) {
            String feedback = tree(answer.getAiFeedbackJson()).path("overallFeedback").asText("");
            return !feedback.isBlank() ? feedback : key.path("sampleAnswer").asText(null);
        }
        String correct = AnswerText.correctAnswer(question.getQuestionType(), display, key);
        String explanation = optionalText(question.getAiExplanation());
        if (correct == null) return explanation;
        return explanation == null ? correct : correct + "\n\n" + explanation;
    }

    private JsonNode tree(String value) {
        try {
            return value == null || value.isBlank() ? json.createObjectNode() : json.readTree(value);
        } catch (java.io.IOException ex) {
            return json.createObjectNode();
        }
    }

    // ------------------------------------------------------------------ Bookmark & Copy Deck

    public StudentDeckDtos.BookmarkResponse toggleBookmark(Long userId, Long deckId) {
        Deck deck = readableDeck(userId, deckId);
        boolean isBookmarked = bookmarks.existsByDeck_DeckIdAndUser_UserId(deckId, userId);

        if (isBookmarked) {
            bookmarks.deleteByDeck_DeckIdAndUser_UserId(deckId, userId);
        } else {
            DeckBookmark bookmark = DeckBookmark.builder()
                    .user(users.getReferenceById(userId))
                    .deck(deck)
                    .build();
            bookmarks.save(bookmark);
        }
        return new StudentDeckDtos.BookmarkResponse(deckId, !isBookmarked);
    }

    public StudentDeckDtos.CopyDeckResponse copyDeck(Long userId, Long deckId, StudentDeckDtos.CopyDeckRequest request) {
        Deck sourceDeck = readableDeck(userId, deckId);

        // Verify it's a readable deck (not PENDING_REVIEW for student decks)
        boolean studentDeck = User.ROLE_STUDENT.equals(sourceDeck.getUser().getRoleName());
        if (studentDeck && !Deck.VISIBILITY_PUBLIC.equals(sourceDeck.getVisibility())) {
            throw new ForbiddenException("Cannot copy this deck.");
        }

        String newTitle = request.newTitle().strip();

        // Validate title uniqueness for personal deck (no course)
        long titleCount = decks.countByOwnerWithoutCourseAndTitle(userId, newTitle, -1L);
        if (titleCount > 0) {
            throw new ResourceConflictException("A deck with this title already exists in your personal library.");
        }

        // Create new deck (private, no course)
        Deck newDeck = decks.saveAndFlush(Deck.builder()
                .user(users.getReferenceById(userId))
                .course(null)
                .module(null)
                .title(newTitle)
                .description(sourceDeck.getDescription())
                .mode(sourceDeck.getMode())
                .isPublic(false)
                .visibility(Deck.VISIBILITY_PRIVATE)
                .reviewStatus("NONE")
                .build());

        // Copy all flashcards from source deck
        List<Flashcard> sourceCards = cards.findByDeckDeckIdOrderByPositionAscCardIdAsc(deckId);
        List<Flashcard> copiedCards = new java.util.ArrayList<>();
        for (Flashcard sourceCard : sourceCards) {
            Flashcard newCard = Flashcard.builder()
                    .deck(newDeck)
                    .position(sourceCard.getPosition())
                    .frontText(sourceCard.getFrontText())
                    .backText(sourceCard.getBackText())
                    .frontImageUrl(sourceCard.getFrontImageUrl())
                    .backImageUrl(sourceCard.getBackImageUrl())
                    .codeLanguage(sourceCard.getCodeLanguage())
                    .codeBody(sourceCard.getCodeBody())
                    .sourceQuestionId(sourceCard.getSourceQuestionId())
                    .build();
            copiedCards.add(newCard);
        }
        if (!copiedCards.isEmpty()) {
            cards.saveAllAndFlush(copiedCards);
        }

        return new StudentDeckDtos.CopyDeckResponse(deckId, newDeck.getDeckId(), newTitle,
                "Deck copied successfully to your personal library.");
    }

    // ------------------------------------------------------------------ access, shared with study/import/FC-12

    /** The caller's own deck, locked for writing. 404 missing, 403 someone else's (a course deck included). */
    public Deck ownedDeck(Long userId, Long deckId) {
        Deck deck = decks.findForUpdate(deckId).orElseThrow(() -> new ResourceNotFoundException("Deck not found."));
        if (!deck.getUser().getUserId().equals(userId)) throw new ForbiddenException("Only the owner can change this deck.");
        return deck;
    }

    /** {@link #ownedDeck} whose content may change: not while public (make private first). */
    public Deck editableDeck(Long userId, Long deckId) {
        Deck deck = ownedDeck(userId, deckId);
        if (Deck.VISIBILITY_PUBLIC.equals(deck.getVisibility())) throw locked();
        return deck;
    }

    private static BaseException locked() {
        return coded(ResponseCode.CONFLICT, "DECK_LOCKED", "A public deck cannot be changed. Make it private first.");
    }

    /** Owner, a public deck, or a manager's course deck the caller is actively enrolled in. */
    public Deck readableDeck(Long userId, Long deckId) {
        Deck deck = decks.findDetail(deckId).orElseThrow(() -> new ResourceNotFoundException("Deck not found."));
        boolean studentDeck = User.ROLE_STUDENT.equals(deck.getUser().getRoleName());
        // Only a student's approved deck (FC-10) is public to all; V42 also marked old manager course decks PUBLIC.
        if (deck.getUser().getUserId().equals(userId)
                || (studentDeck && Deck.VISIBILITY_PUBLIC.equals(deck.getVisibility()) && REVIEW_APPROVED.equals(deck.getReviewStatus()))) {
            return deck;
        }
        boolean courseDeck = deck.getCourse() != null && !studentDeck;
        if (courseDeck && enrollments.existsByCourse_CourseIdAndUser_UserIdAndStatus(
                deck.getCourse().getCourseId(), userId, Enrollment.STATUS_ACTIVE)) return deck;
        throw new ForbiddenException("You cannot study this deck.");
    }

    private Flashcard ownedCard(Long userId, Long cardId) {
        Flashcard card = cards.findDetail(cardId).orElseThrow(() -> new ResourceNotFoundException("Card not found."));
        editableDeck(userId, card.getDeck().getDeckId());
        return card;
    }

    private Course enrolledCourse(Long userId, Long courseId) {
        Course course = courses.findById(courseId).orElseThrow(() -> new ResourceNotFoundException("Course not found."));
        if (!enrollments.existsByCourse_CourseIdAndUser_UserIdAndStatus(courseId, userId, Enrollment.STATUS_ACTIVE)) {
            throw new ForbiddenException("You are not enrolled in this course.");
        }
        return course;
    }

    // ------------------------------------------------------------------ card rules by deck mode

    /** Validates the card against its deck mode and writes it; unused faces are stored as "" (columns are NOT NULL). */
    static void apply(Flashcard card, String mode, CardWrite request) {
        String front = optionalText(request.frontText());
        String back = optionalText(request.backText());
        String frontImg = optionalText(request.frontImageUrl());
        String backImg = optionalText(request.backImageUrl());
        String code = request.codeBody() == null || request.codeBody().isBlank() ? null : request.codeBody();
        String language = optionalText(request.codeLanguage());
        if (language != null) language = language.toUpperCase(Locale.ROOT);
        switch (mode) {
            case "CODE_SNIPPET" -> {
                require(front, "frontText");
                require(code, "codeBody");
                require(language, "codeLanguage");
            }
            case "CODE_OUTPUT" -> {
                require(code, "codeBody");
                require(back, "backText");
            }
            default -> {
                if (front == null && frontImg == null) {
                    throw new BadRequestException("frontText or frontImageUrl is required for this deck mode.");
                }
                if (back == null && backImg == null) {
                    throw new BadRequestException("backText or backImageUrl is required for this deck mode.");
                }
            }
        }
        if (language != null && !CODE_LANGUAGES.contains(language)) {
            throw new BadRequestException("codeLanguage must be one of JAVA, PYTHON, C, CPP.");
        }
        card.setFrontText(front == null ? "" : front);
        card.setBackText(back == null ? "" : back);
        card.setFrontImageUrl(frontImg);
        card.setBackImageUrl(backImg);
        card.setCodeBody(code);
        card.setCodeLanguage(language);
    }

    /** FC-05: fields not sent keep their stored value; a sent blank value clears it (and may then fail validation). */
    private static CardWrite merged(Flashcard card, CardWrite request) {
        return new CardWrite(
                request.frontText() != null ? request.frontText() : card.getFrontText(),
                request.backText() != null ? request.backText() : card.getBackText(),
                request.codeLanguage() != null ? request.codeLanguage() : card.getCodeLanguage(),
                request.codeBody() != null ? request.codeBody() : card.getCodeBody(),
                request.frontImageUrl() != null ? request.frontImageUrl() : card.getFrontImageUrl(),
                request.backImageUrl() != null ? request.backImageUrl() : card.getBackImageUrl());
    }

    private static void require(String value, String field) {
        if (value == null) throw new BadRequestException(field + " is required for this deck mode.");
    }

    static BaseException coded(ResponseCode status, String code, String message) {
        return new BaseException(status, message, Map.of("code", code));
    }

    static String optionalText(String value) { return value == null || value.isBlank() ? null : value.strip(); }

    DeckView view(Deck deck, long cardCount) {
        return new DeckView(deck.getDeckId(), deck.getTitle(), deck.getDescription(), deck.getMode(),
                deck.getCourse() == null ? null : deck.getCourse().getCourseId(),
                deck.getCourse() == null ? null : deck.getCourse().getTitle(), cardCount, deck.getVisibility(),
                deck.getReviewStatus(), deck.getReviewNote(), deck.getCreatedAt(),
                deck.getModule() == null ? null : deck.getModule().getModuleId(),
                deck.getModule() == null ? null : deck.getModule().getTitle());
    }

    static CardView cardView(Flashcard card) {
        return new CardView(card.getCardId(), card.getDeck().getDeckId(), card.getFrontText(), card.getBackText(),
                card.getCodeLanguage(), card.getCodeBody(), card.getPosition(), card.getFrontImageUrl(), card.getBackImageUrl());
    }
}
