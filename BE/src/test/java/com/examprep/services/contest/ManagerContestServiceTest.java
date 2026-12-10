package com.examprep.services.contest;

import com.examprep.dto.ContestDtos;
import com.examprep.dto.PageResponse;
import com.examprep.entities.Contest;
import com.examprep.entities.Course;
import com.examprep.entities.Discount;
import com.examprep.entities.Exam;
import com.examprep.entities.User;
import com.examprep.exceptions.BaseException;
import com.examprep.repositories.ContestParticipantRepository;
import com.examprep.repositories.ContestRepository;
import com.examprep.repositories.ContestRewardRepository;
import com.examprep.repositories.CourseManagerRepository;
import com.examprep.repositories.CourseRepository;
import com.examprep.repositories.DiscountRepository;
import com.examprep.repositories.ExamRepository;
import com.examprep.repositories.NotificationRepository;
import com.examprep.repositories.UserNotificationRepository;
import com.examprep.repositories.UserRepository;
import com.examprep.security.UserPrincipal;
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
import org.springframework.data.jpa.domain.Specification;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ManagerContestServiceTest {

    @Mock private ContestRepository contestRepository;
    @Mock private ContestRewardRepository rewardRepository;
    @Mock private ContestParticipantRepository participantRepository;
    @Mock private DiscountRepository discountRepository;
    @Mock private ExamRepository examRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private CourseManagerRepository assignmentRepository;
    @Mock private UserRepository userRepository;
    @Mock private NotificationRepository notificationRepository;
    @Mock private UserNotificationRepository userNotificationRepository;
    @Mock private ContestRules rules;

    private ManagerContestService service;
    private UserPrincipal admin;

    @BeforeEach
    void setUp() {
        service = new ManagerContestService(
                contestRepository, rewardRepository, participantRepository,
                discountRepository, examRepository, courseRepository,
                assignmentRepository, userRepository, notificationRepository,
                userNotificationRepository, rules
        );
        admin = UserPrincipal.builder().id(1L).role(User.ROLE_ADMIN).build();
    }

    @Test
    @DisplayName("[Normal] list - returns empty page for admin and rejects invalid status")
    void list_whenAdmin_shouldReturnPageAndValidateStatus() {
        // Arrange
        when(contestRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(Page.empty());

        // Act
        PageResponse<ContestDtos.ListItem> page = service.list(admin, null, null, null, null, null, 0, 10, "createdAt,desc");

        // Assert
        assertTrue(page.getContent().isEmpty());
        assertThrows(BaseException.class,
                () -> service.list(admin, null, "BAD_STATUS", null, null, null, 0, 10, "createdAt,desc"));
    }

    @Test
    @DisplayName("[Abnormal] publish - throws BaseException when contest is not DRAFT")
    void publish_whenNotDraft_shouldThrowConflict() {
        // Arrange
        User mgr = User.builder().userId(1L).build();
        Course course = Course.builder().courseId(5L).manager(mgr).build();
        Contest published = Contest.builder().contestId(10L).course(course).status("PUBLISHED").build();
        when(contestRepository.findForUpdate(10L)).thenReturn(Optional.of(published));

        // Act & Assert
        assertThrows(BaseException.class, () -> service.publish(admin, 10L));
    }

    @Test
    @DisplayName("[Normal] cancel - cancels contest with no participants and sets cancelledAt")
    void cancel_whenNoParticipants_shouldMarkCancelled() {
        // Arrange
        User mgr = User.builder().userId(1L).build();
        Course course = Course.builder().courseId(5L).title("Java").manager(mgr).build();
        Exam exam = Exam.builder().examId(2L).title("Quiz").durationMinutes(30).maxScore(BigDecimal.TEN).build();
        Contest contest = Contest.builder()
                .contestId(10L).title("Spring Cup").course(course).exam(exam)
                .status("DRAFT").startTime(Instant.now().plusSeconds(3600))
                .endTime(Instant.now().plusSeconds(7200)).build();

        when(contestRepository.findForUpdate(10L)).thenReturn(Optional.of(contest));
        when(participantRepository.findByContestContestIdOrderByParticipantIdAsc(10L)).thenReturn(List.of());
        when(rewardRepository.findByContestContestIdOrderByRankPositionAsc(10L)).thenReturn(List.of());
        when(participantRepository.countByContestContestId(10L)).thenReturn(0L);
        when(examRepository.findQuestionTypesByExamIds(List.of(2L))).thenReturn(List.of());
        when(contestRepository.randomQuestionCounts(List.of(2L))).thenReturn(List.of());
        when(rules.remaining(anyList())).thenReturn(java.util.Map.of(7L, 100L));
        when(rules.remaining(anyList())).thenReturn(java.util.Map.of(7L, 100L));

        // Act
        ContestDtos.Detail detail = service.cancel(admin, 10L, "Schedule change");

        // Assert
        assertEquals("CANCELLED", contest.getStatus());
        assertNotNull(contest.getCancelledAt());
        assertEquals("CANCELLED", detail.storedStatus());
    }

    @Test
    @DisplayName("[Normal] delete - soft-deletes DRAFT contest and rejects non-DRAFT")
    void delete_whenDraftOrPublished_shouldSoftDeleteOrThrow() {
        // Draft succeeds
        User mgr = User.builder().userId(1L).build();
        Course course = Course.builder().courseId(5L).manager(mgr).build();
        Contest draft = Contest.builder().contestId(10L).course(course).status("DRAFT").build();
        when(contestRepository.findForUpdate(10L)).thenReturn(Optional.of(draft));
        service.delete(admin, 10L);
        assertNotNull(draft.getDeletedAt());

        // Published throws
        Contest published = Contest.builder().contestId(11L).course(course).status("PUBLISHED").build();
        when(contestRepository.findForUpdate(11L)).thenReturn(Optional.of(published));
        assertThrows(BaseException.class, () -> service.delete(admin, 11L));
    }

    @Test
    @DisplayName("[Abnormal] leaderboard - throws RANKING_NOT_READY conflict when ranking is not READY")
    void leaderboard_whenRankingNotReady_shouldThrowConflict() {
        // Arrange
        Contest contest = Contest.builder()
                .contestId(10L).status("PUBLISHED")
                .startTime(Instant.now().minusSeconds(3600))
                .endTime(Instant.now().plusSeconds(3600)).build();
        when(contestRepository.findLive(10L)).thenReturn(Optional.of(contest));

        // Act & Assert
        assertThrows(BaseException.class, () -> service.leaderboard(admin, 10L, 0, 10));
    }

    @Test
    @DisplayName("[Normal] create, publish, examOptions, and discountOptions - manages contest lifecycle")
    void createPublishAndOptions_whenValid_shouldSucceed() {
        User mgr = User.builder().userId(1L).build();
        Course course = Course.builder().courseId(5L).title("Java").manager(mgr).build();
        Exam exam = Exam.builder().examId(2L).title("Quiz").course(course).mode("CONTEST")
                .status("PUBLISHED").durationMinutes(30).maxScore(BigDecimal.TEN).build();
        Discount d = Discount.builder().discountId(7L).code("TOP1").name("Top 1")
                .discountType("PERCENT").percent(BigDecimal.valueOf(20)).accessType("CLAIM_REQUIRED").isActive(true)
                .usageLimit(100).usedCount(0).build();
        Contest saved = Contest.builder().contestId(10L).title("Cup").description("Desc")
                .course(course).exam(exam).status("DRAFT")
                .startTime(Instant.now().plusSeconds(3600)).endTime(Instant.now().plusSeconds(7200)).build();

        when(examRepository.findForUpdate(2L)).thenReturn(Optional.of(exam));
        when(discountRepository.findAllById(anySet())).thenReturn(List.of(d));
        when(contestRepository.save(any(Contest.class))).thenReturn(saved);
        when(contestRepository.saveAndFlush(any(Contest.class))).thenReturn(saved);
        when(contestRepository.findForUpdate(10L)).thenReturn(Optional.of(saved));
        when(rewardRepository.findByContestContestIdOrderByRankPositionAsc(10L)).thenReturn(List.of(
                com.examprep.entities.ContestReward.builder().rewardId(1L).contest(saved).rankPosition(1).discount(d).build()
        ));
        when(participantRepository.countByContestContestId(10L)).thenReturn(0L);
        when(examRepository.findQuestionTypesByExamIds(List.of(2L))).thenReturn(List.of());
        when(contestRepository.randomQuestionCounts(List.of(2L))).thenReturn(List.of());
        when(rules.remaining(anyList())).thenReturn(java.util.Map.of(7L, 100L));
        when(rules.remaining(anyList())).thenReturn(java.util.Map.of(7L, 100L));

        ContestDtos.ContestWrite write = new ContestDtos.ContestWrite(
                "Cup", "Desc", 2L,
                Instant.now().plusSeconds(3600), Instant.now().plusSeconds(7200),
                List.of(new ContestDtos.RewardWrite(1, 7L))
        );
        ContestDtos.Detail created = service.create(admin, write);
        assertEquals(10L, created.contestId());

        ContestDtos.Detail published = service.publish(admin, 10L);
        assertEquals("PUBLISHED", published.storedStatus());

        when(courseRepository.findById(5L)).thenReturn(Optional.of(course));
        when(contestRepository.findEligibleExams(eq(5L), any(), any())).thenReturn(new PageImpl<>(List.of(exam)));
        when(discountRepository.findContestPrizes(any(), any(), any())).thenReturn(new PageImpl<>(List.of(d)));
        assertEquals(1, service.examOptions(admin, 5L, null, 0, 10).getTotalElements());
        assertEquals(1, service.discountOptions(null, 0, 10).getTotalElements());
    }

    @Test
    @DisplayName("[Normal] update & leaderboard - updates DRAFT/ONGOING contests, rejects REWARDED, and returns leaderboard")
    void updateAndLeaderboard_whenDifferentStatuses_shouldBehaveCorrectly() {
        Course course = Course.builder().courseId(5L).title("Java").manager(User.builder().userId(1L).build()).build();
        Exam exam = Exam.builder().examId(2L).course(course).mode("CONTEST").status("PUBLISHED").durationMinutes(60).build();
        Discount d = Discount.builder().discountId(7L).code("TOP1").name("Top 1")
                .discountType("PERCENT").percent(BigDecimal.valueOf(20)).accessType("CLAIM_REQUIRED").isActive(true)
                .usageLimit(100).usedCount(0).build();
        Instant start = Instant.now().plusSeconds(3600);
        Instant end = Instant.now().plusSeconds(7200);
        Contest draft = Contest.builder().contestId(10L).title("Old").description("Old desc")
                .course(course).exam(exam).status("DRAFT").startTime(start).endTime(end).build();

        when(contestRepository.findForUpdate(10L)).thenReturn(Optional.of(draft));
        when(examRepository.findForUpdate(2L)).thenReturn(Optional.of(exam));
        when(discountRepository.findAllById(anySet())).thenReturn(List.of(d));
        when(rewardRepository.findByContestContestIdOrderByRankPositionAsc(10L)).thenReturn(List.of());
        when(participantRepository.countByContestContestId(10L)).thenReturn(0L);
        when(examRepository.findQuestionTypesByExamIds(List.of(2L))).thenReturn(List.of());
        when(contestRepository.randomQuestionCounts(List.of(2L))).thenReturn(List.of());
        when(rules.remaining(anyList())).thenReturn(java.util.Map.of(7L, 100L));

        ContestDtos.Detail updatedDraft = service.update(admin, 10L, new ContestDtos.ContestWrite(
                "New Title", "New Desc", 2L, start.plusSeconds(60), end.plusSeconds(60),
                List.of(new ContestDtos.RewardWrite(1, 7L))));
        assertEquals("New Title", updatedDraft.title());

        // ONGOING: extend endTime succeeds
        Instant past = Instant.now().minusSeconds(600);
        Instant future = Instant.now().plusSeconds(3000);
        Contest ongoing = Contest.builder().contestId(11L).title("Live").description("D")
                .course(course).exam(exam).status("PUBLISHED").startTime(past).endTime(future).build();
        when(contestRepository.findForUpdate(11L)).thenReturn(Optional.of(ongoing));
        when(rewardRepository.findByContestContestIdOrderByRankPositionAsc(11L)).thenReturn(List.of(
                com.examprep.entities.ContestReward.builder().rewardId(1L).contest(ongoing).rankPosition(1).discount(d).build()
        ));
        when(participantRepository.countByContestContestId(11L)).thenReturn(3L);

        ContestDtos.Detail updatedOngoing = service.update(admin, 11L, new ContestDtos.ContestWrite(
                "Live v2", "D2", 2L, past, future.plusSeconds(600),
                List.of(new ContestDtos.RewardWrite(1, 7L))));
        assertEquals("Live v2", updatedOngoing.title());

        // REWARDED throws
        Contest rewarded = Contest.builder().contestId(12L).course(course).exam(exam).status("REWARDED")
                .startTime(past.minusSeconds(7200)).endTime(past).build();
        when(contestRepository.findForUpdate(12L)).thenReturn(Optional.of(rewarded));
        assertThrows(com.examprep.exceptions.BaseException.class, () -> service.update(admin, 12L,
                new ContestDtos.ContestWrite("X", "Y", 2L, past, future, List.of())));

        // Leaderboard
        when(contestRepository.findLive(12L)).thenReturn(Optional.of(rewarded));
        when(rewardRepository.findByContestContestIdOrderByRankPositionAsc(12L)).thenReturn(List.of());
        when(participantRepository.findRanked(eq(12L), any())).thenReturn(new PageImpl<>(List.of()));
        assertTrue(service.leaderboard(admin, 12L, 0, 10).getContent().isEmpty());
    }

    @Test
    @DisplayName("[Abnormal] create - rejects contest when endTime is before startTime or blank title (DEF-072)")
    void create_whenEndBeforeStartOrBlankTitle_shouldThrow() {
        Instant now = Instant.now();
        assertThrows(com.examprep.exceptions.BaseException.class, () -> service.create(admin,
                new ContestDtos.ContestWrite("  ", "Desc", 2L, now.plusSeconds(3600), now.plusSeconds(7200), List.of())));
        assertThrows(com.examprep.exceptions.BaseException.class, () -> service.create(admin,
                new ContestDtos.ContestWrite("Spring Contest", "Desc", 2L, now.plusSeconds(7200), now.plusSeconds(3600), List.of())));
    }
}
