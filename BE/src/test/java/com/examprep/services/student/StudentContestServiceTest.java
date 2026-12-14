package com.examprep.services.student;

import com.examprep.dto.student.ClaimRewardResponseDto;
import com.examprep.dto.student.ContestDetailDto;
import com.examprep.dto.student.ContestResultDto;
import com.examprep.entities.Contest;
import com.examprep.entities.ContestParticipant;
import com.examprep.entities.ContestReward;
import com.examprep.entities.Course;
import com.examprep.entities.Discount;
import com.examprep.entities.Exam;
import com.examprep.entities.ExamAttempt;
import com.examprep.entities.User;
import com.examprep.exceptions.BaseException;
import com.examprep.exceptions.ResourceNotFoundException;
import com.examprep.repositories.*;
import com.examprep.services.AttemptPaperFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("StudentContestServiceImpl Unit Tests")
class StudentContestServiceTest {

    @Mock
    private ContestRepository contestRepository;
    @Mock
    private ContestParticipantRepository participantRepository;
    @Mock
    private ContestRewardRepository rewardRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private ExamAttemptRepository examAttemptRepository;
    @Mock
    private ExamQuestionRepository examQuestionRepository;
    @Mock
    private AttemptPaperFactory attemptPaperFactory;
    @Mock
    private AttemptAnswerRepository answerRepository;

    @InjectMocks
    private StudentContestServiceImpl contestService;

    @Test
    @DisplayName("[Normal] registerContest - saves participant and returns updated count")
    void registerContest_whenUpcomingPublishedAndNotFull_shouldSaveParticipant() {
        // Arrange
        Contest contest = Contest.builder()
                .contestId(1L)
                .status("PUBLISHED")
                .startTime(Instant.now().plusSeconds(3600))
                .maxParticipants(50)
                .build();
        User user = User.builder().userId(10L).build();
        when(contestRepository.findForUpdate(1L)).thenReturn(Optional.of(contest));
        when(participantRepository.existsByContest_ContestIdAndUser_UserId(1L, 10L)).thenReturn(false);
        when(participantRepository.countByContest_ContestId(1L)).thenReturn(5L, 6L);
        when(userRepository.findById(10L)).thenReturn(Optional.of(user));

        // Act
        Map<String, Object> result = contestService.registerContest(1L, 10L);

        // Assert
        assertEquals(1L, result.get("contestId"));
        assertEquals(6L, result.get("registeredCount"));
        verify(participantRepository, times(1)).save(any(ContestParticipant.class));
    }

    @Test
    @DisplayName("[Abnormal] registerContest - throws ResourceNotFoundException when contest missing")
    void registerContest_whenContestNotFound_shouldThrowResourceNotFound() {
        // Arrange
        when(contestRepository.findForUpdate(1L)).thenReturn(Optional.empty());

        // Act & Assert
        assertThrows(ResourceNotFoundException.class, () -> contestService.registerContest(1L, 10L));
        verify(participantRepository, never()).save(any());
    }

    @Test
    @DisplayName("[Abnormal] registerContest - throws ResourceNotFoundException when contest is DRAFT")
    void registerContest_whenContestIsDraft_shouldThrowResourceNotFound() {
        // Arrange
        Contest draft = Contest.builder().contestId(1L).status("DRAFT").build();
        when(contestRepository.findForUpdate(1L)).thenReturn(Optional.of(draft));

        // Act & Assert
        assertThrows(ResourceNotFoundException.class, () -> contestService.registerContest(1L, 10L));
    }

    @Test
    @DisplayName("[Abnormal] registerContest - throws CONFLICT when contest already started")
    void registerContest_whenAlreadyStarted_shouldThrowConflict() {
        // Arrange
        Contest contest = Contest.builder()
                .contestId(1L)
                .status("PUBLISHED")
                .startTime(Instant.now().minusSeconds(100))
                .build();
        when(contestRepository.findForUpdate(1L)).thenReturn(Optional.of(contest));

        // Act
        BaseException ex = assertThrows(BaseException.class, () -> contestService.registerContest(1L, 10L));

        // Assert
        assertEquals("RESOURCE_CONFLICT", ex.getResponseCode().getCode());
    }

    @Test
    @DisplayName("[Abnormal] registerContest - throws CONFLICT when student already registered")
    void registerContest_whenAlreadyRegistered_shouldThrowConflict() {
        // Arrange
        Contest contest = Contest.builder()
                .contestId(1L)
                .status("PUBLISHED")
                .startTime(Instant.now().plusSeconds(3600))
                .build();
        when(contestRepository.findForUpdate(1L)).thenReturn(Optional.of(contest));
        when(participantRepository.existsByContest_ContestIdAndUser_UserId(1L, 10L)).thenReturn(true);

        // Act
        BaseException ex = assertThrows(BaseException.class, () -> contestService.registerContest(1L, 10L));

        // Assert
        assertEquals("RESOURCE_CONFLICT", ex.getResponseCode().getCode());
        verify(participantRepository, never()).save(any());
    }

    @Test
    @DisplayName("[Boundary] registerContest - throws CONFLICT when participant count reaches maxParticipants")
    void registerContest_whenContestFull_shouldThrowConflict() {
        // Arrange
        Contest contest = Contest.builder()
                .contestId(1L)
                .status("PUBLISHED")
                .startTime(Instant.now().plusSeconds(3600))
                .maxParticipants(10)
                .build();
        when(contestRepository.findForUpdate(1L)).thenReturn(Optional.of(contest));
        when(participantRepository.existsByContest_ContestIdAndUser_UserId(1L, 10L)).thenReturn(false);
        when(participantRepository.countByContest_ContestId(1L)).thenReturn(10L);

        // Act
        BaseException ex = assertThrows(BaseException.class, () -> contestService.registerContest(1L, 10L));

        // Assert
        assertEquals("RESOURCE_CONFLICT", ex.getResponseCode().getCode());
        verify(participantRepository, never()).save(any());
    }

    @Test
    @DisplayName("[Abnormal] startContest - throws FORBIDDEN when contest has not started yet")
    void startContest_whenBeforeStartTime_shouldThrowForbidden() {
        // Arrange
        Contest contest = Contest.builder()
                .contestId(1L)
                .status("PUBLISHED")
                .startTime(Instant.now().plusSeconds(600))
                .build();
        when(contestRepository.findLive(1L)).thenReturn(Optional.of(contest));

        // Act
        BaseException ex = assertThrows(BaseException.class, () -> contestService.startContest(1L, 10L));

        // Assert
        assertEquals("FORBIDDEN", ex.getResponseCode().getCode());
    }

    @Test
    @DisplayName("[Normal] listContests - returns empty page when no contests match")
    void listContests_whenEmpty_shouldReturnEmptyPage() {
        // Arrange
        when(contestRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(org.springframework.data.domain.Page.empty());

        // Act
        org.springframework.data.domain.Page<?> page = contestService.listContests("UPCOMING", null, null, null, 0, 10, 10L);

        // Assert
        assertTrue(page.isEmpty());
    }

    @Test
    @DisplayName("[Normal] getLeaderboard - returns empty rows with message when contest has not ended")
    void getLeaderboard_whenContestOngoing_shouldReturnWaitingMessage() {
        // Arrange
        Contest c = Contest.builder()
                .contestId(1L).status("PUBLISHED").endTime(Instant.now().plusSeconds(3600)).build();
        when(contestRepository.findLive(1L)).thenReturn(Optional.of(c));

        // Act
        Map<String, Object> res = contestService.getLeaderboard(1L, 10L);

        // Assert
        assertTrue(((java.util.List<?>) res.get("rows")).isEmpty());
        assertEquals("Leaderboard will be available after the contest ends", res.get("message"));
    }

    @Test
    @DisplayName("[Abnormal] getContestResult - throws CONFLICT when contest has not ended")
    void getContestResult_whenContestOngoing_shouldThrowConflict() {
        // Arrange
        Contest c = Contest.builder()
                .contestId(1L).status("PUBLISHED").endTime(Instant.now().plusSeconds(3600)).build();
        when(contestRepository.findLive(1L)).thenReturn(Optional.of(c));

        // Act & Assert
        assertThrows(BaseException.class, () -> contestService.getContestResult(1L, 10L));
    }

    @Test
    @DisplayName("[Normal] getContestDetail - returns contest details with rewards and participant status")
    void getContestDetail_whenPublishedAndRegistered_shouldReturnDetail() {
        Course course = Course.builder().courseId(3L).title("DSA").build();
        Contest c = Contest.builder().contestId(1L).course(course).title("Spring Contest")
                .status("REWARDED").startTime(Instant.now().minusSeconds(7200))
                .endTime(Instant.now().minusSeconds(3600)).durationMinutes(60).maxParticipants(100).build();
        Discount d = Discount.builder().code("TOP1").discountType("PERCENT").percent(BigDecimal.valueOf(50)).build();
        ContestReward r1 = ContestReward.builder().rewardId(5L).contest(c).rankPosition(1)
                .rewardType("DISCOUNT").name("1st Prize").discount(d).claimed(false).build();
        ContestParticipant cp = ContestParticipant.builder().participantId(11L).contest(c)
                .user(User.builder().userId(10L).fullName("An").build())
                .rank(1).score(BigDecimal.valueOf(95)).attemptId(77L)
                .rewardGrantedAt(Instant.now().minusSeconds(60)).rewardClaimed(false).build();
        ExamAttempt att = ExamAttempt.builder().attemptId(77L).status("GRADED").build();

        when(contestRepository.findById(1L)).thenReturn(Optional.of(c));
        when(participantRepository.countByContest_ContestId(1L)).thenReturn(15L);
        when(rewardRepository.findByContest_ContestId(1L)).thenReturn(List.of(r1));
        when(participantRepository.findByContest_ContestIdAndUser_UserId(1L, 10L)).thenReturn(Optional.of(cp));
        when(examAttemptRepository.findById(77L)).thenReturn(Optional.of(att));

        ContestDetailDto dto = contestService.getContestDetail(1L, 10L);
        assertEquals("Spring Contest", dto.getTitle());
        assertTrue(dto.isRegistered());
        assertEquals("FINISHED", dto.getParticipationStatus());
        assertNotNull(dto.getRewardInfo());
        assertTrue(dto.getRewardInfo().isClaimable());
    }

    @Test
    @DisplayName("[Normal] claimReward - marks reward and participant as claimed")
    void claimReward_whenEligible_shouldMarkClaimed() {
        Contest c = Contest.builder().contestId(1L).status("REWARDED")
                .endTime(Instant.now().minusSeconds(1000)).build();
        User u = User.builder().userId(10L).fullName("An").build();
        ContestParticipant cp = ContestParticipant.builder().participantId(11L).contest(c).user(u)
                .rank(1).rewardGrantedAt(Instant.now().minusSeconds(100)).rewardClaimed(false).build();
        ContestReward reward = ContestReward.builder().rewardId(5L).contest(c).rankPosition(1)
                .rewardType("VOUCHER").name("1st Prize").claimed(false).build();

        when(contestRepository.findLive(1L)).thenReturn(Optional.of(c));
        when(participantRepository.findByContest_ContestIdAndUser_UserId(1L, 10L)).thenReturn(Optional.of(cp));
        when(rewardRepository.findByRewardIdAndContest_ContestId(5L, 1L)).thenReturn(Optional.of(reward));
        when(userRepository.findById(10L)).thenReturn(Optional.of(u));

        ClaimRewardResponseDto res = contestService.claimReward(1L, 5L, 10L);
        assertTrue(res.isClaimed());
        verify(rewardRepository).save(reward);
        verify(participantRepository).save(cp);
    }

    @Test
    @DisplayName("[Normal] getLeaderboard & getContestResult - returns ranked rows after contest ends")
    void getLeaderboardAndResult_whenEnded_shouldReturnRankedEntries() {
        Exam exam = Exam.builder().examId(9L).maxScore(BigDecimal.TEN).build();
        Contest c = Contest.builder().contestId(1L).exam(exam).status("RANKED")
                .endTime(Instant.now().minusSeconds(1000)).build();
        User u = User.builder().userId(10L).fullName("An").email("an@test.com").build();
        ContestParticipant cp = ContestParticipant.builder().participantId(11L).contest(c).user(u)
                .rank(1).score(BigDecimal.TEN).attemptId(77L).build();
        ExamAttempt att = ExamAttempt.builder().attemptId(77L).status("GRADED").totalScore(BigDecimal.TEN).build();

        when(contestRepository.findLive(1L)).thenReturn(Optional.of(c));
        when(participantRepository.findByContest_ContestIdAndRankIsNotNullOrderByRankAscParticipantIdAsc(1L)).thenReturn(List.of(cp));
        when(participantRepository.findByContest_ContestIdAndUser_UserId(1L, 10L)).thenReturn(Optional.of(cp));
        when(examAttemptRepository.findById(77L)).thenReturn(Optional.of(att));
        when(answerRepository.findWithQuestionByAttemptId(77L)).thenReturn(List.of());

        Map<String, Object> lb = contestService.getLeaderboard(1L, 10L);
        assertEquals(1, ((List<?>) lb.get("rows")).size());

        ContestResultDto res = contestService.getContestResult(1L, 10L);
        assertEquals(1, res.getRank());
        assertEquals(BigDecimal.TEN, res.getScore());
    }

    @Test
    @DisplayName("[Normal] listContestHistory - returns paged finished contest history")
    void listContestHistory_whenParticipated_shouldReturnPagedHistory() {
        Course course = Course.builder().courseId(3L).title("DSA").build();
        Contest c = Contest.builder().contestId(1L).course(course).title("Spring Cup")
                .status("REWARDED").startTime(Instant.now().minusSeconds(7200))
                .endTime(Instant.now().minusSeconds(3600)).build();
        User u = User.builder().userId(10L).fullName("An").build();
        ContestParticipant cp = ContestParticipant.builder().participantId(11L).contest(c).user(u)
                .rank(1).score(BigDecimal.TEN).finishedAt(Instant.now().minusSeconds(3700)).build();

        when(participantRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(cp)));
        when(rewardRepository.findByContest_ContestId(1L)).thenReturn(List.of());

        org.springframework.data.domain.Page<?> history = contestService.listContestHistory(null, null, null, 0, 10, 10L);
        assertEquals(1, history.getTotalElements());
    }

    @Test
    @DisplayName("[Normal] startContest - resumes active IN_PROGRESS attempt with frozen paper")
    void startContest_whenActiveAttemptExists_shouldReturnStartDto() {
        Exam exam = Exam.builder().examId(9L).maxScore(BigDecimal.TEN).build();
        Contest c = Contest.builder().contestId(1L).exam(exam).status("PUBLISHED")
                .startTime(Instant.now().minusSeconds(600)).endTime(Instant.now().plusSeconds(3000))
                .durationMinutes(45).build();
        ContestParticipant cp = ContestParticipant.builder().participantId(11L).contest(c).attemptId(77L).build();
        ExamAttempt active = ExamAttempt.builder().attemptId(77L).exam(exam).status("IN_PROGRESS")
                .deadlineAt(Instant.now().plusSeconds(2000)).build();
        com.examprep.entities.Question q = com.examprep.entities.Question.builder()
                .questionId(5L).questionType("SINGLE_CHOICE").content("What is 1+1?").build();
        com.examprep.entities.AttemptAnswer ans = com.examprep.entities.AttemptAnswer.builder()
                .attemptAnswerId(1L).question(q)
                .displaySnapshot("{\"questionId\":5,\"questionType\":\"SINGLE_CHOICE\",\"content\":\"What is 1+1?\",\"options\":[]}")
                .build();

        when(contestRepository.findLive(1L)).thenReturn(Optional.of(c));
        when(userRepository.findForUpdate(10L)).thenReturn(Optional.of(User.builder().userId(10L).build()));
        when(participantRepository.findByContest_ContestIdAndUser_UserId(1L, 10L)).thenReturn(Optional.of(cp));
        when(examAttemptRepository.lockById(77L)).thenReturn(Optional.of(active));
        when(answerRepository.findByAttemptIdOrdered(77L)).thenReturn(List.of(ans));
        when(attemptPaperFactory.read(anyString(), eq(com.examprep.dto.attempt.Snapshots.DisplayQuestion.class)))
                .thenReturn(new com.examprep.dto.attempt.Snapshots.DisplayQuestion(
                        5L, 1, "SINGLE_CHOICE", "What is 1+1?", List.of(), null, null, null));

        com.examprep.dto.student.ContestStartResponseDto res = contestService.startContest(1L, 10L);
        assertEquals(77L, res.getAttemptId());
        assertEquals(1, res.getQuestions().size());
    }

    @Test
    @DisplayName("[Normal] listContests & startContest - lists UPCOMING contests and freezes paper for new attempt")
    void listContestsAndStartNewAttempt_whenValid_shouldReturnListAndFreezePaper() {
        Exam exam = Exam.builder().examId(9L).title("Cup Exam").maxScore(BigDecimal.TEN).durationMinutes(45).build();
        Contest upcoming = Contest.builder().contestId(2L).title("Spring Cup").exam(exam).status("PUBLISHED")
                .startTime(Instant.now().plusSeconds(3600)).endTime(Instant.now().plusSeconds(7200))
                .durationMinutes(45).build();
        when(contestRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(upcoming)));
        when(participantRepository.countByContests(List.of(2L))).thenReturn(List.of());
        when(participantRepository.findRegisteredContestIds(10L, List.of(2L))).thenReturn(List.of());
        when(rewardRepository.findByContest_ContestIdIn(List.of(2L))).thenReturn(List.of());

        org.springframework.data.domain.Page<?> list = contestService.listContests("UPCOMING", null, null, null, 0, 10, 10L);
        assertEquals(1, list.getTotalElements());

        // Start new attempt (freezePaper)
        Contest ongoing = Contest.builder().contestId(3L).exam(exam).status("PUBLISHED")
                .startTime(Instant.now().minusSeconds(600)).endTime(Instant.now().plusSeconds(3000))
                .durationMinutes(45).build();
        ContestParticipant cp = ContestParticipant.builder().participantId(22L).contest(ongoing).build();
        com.examprep.entities.Question q = com.examprep.entities.Question.builder()
                .questionId(5L).questionType("SINGLE_CHOICE").content("Q5").scoringVersion(1).build();
        ExamAttempt savedAttempt = ExamAttempt.builder().attemptId(88L).exam(exam).status("IN_PROGRESS").build();

        when(contestRepository.findLive(3L)).thenReturn(Optional.of(ongoing));
        when(participantRepository.findByContest_ContestIdAndUser_UserId(3L, 10L)).thenReturn(Optional.of(cp));
        when(userRepository.findForUpdate(10L)).thenReturn(Optional.of(User.builder().userId(10L).build()));
        when(examAttemptRepository.save(any(ExamAttempt.class))).thenAnswer(inv -> {
            ExamAttempt a = inv.getArgument(0);
            a.setAttemptId(88L);
            return a;
        });
        when(attemptPaperFactory.resolve(eq(exam), any(), anyLong())).thenReturn(
                new com.examprep.services.AttemptPaperFactory.Paper(
                        List.of(new com.examprep.services.AttemptPaperFactory.Item(q, BigDecimal.ONE)),
                        123L));
        when(attemptPaperFactory.optionsOf(anyList())).thenReturn(java.util.Map.of());
        when(attemptPaperFactory.groupsOf(anyList())).thenReturn(java.util.Map.of());
        when(attemptPaperFactory.write(any())).thenReturn("{\"questionId\":5,\"questionType\":\"SINGLE_CHOICE\",\"content\":\"Q5\",\"options\":[]}");
        when(attemptPaperFactory.key(eq(q), anyList())).thenReturn(
                new com.examprep.dto.attempt.Snapshots.KeySnapshot(List.of(1L), List.of(), List.of(), List.of(), null, null));
        when(attemptPaperFactory.display(eq(q), any(), anyList(), anyInt(), any(), any())).thenReturn(
                new com.examprep.dto.attempt.Snapshots.DisplayQuestion(5L, 1, "SINGLE_CHOICE", "Q5", List.of(), null, null, null));
        when(answerRepository.findByAttemptIdOrdered(88L)).thenReturn(List.of(
                com.examprep.entities.AttemptAnswer.builder().attemptAnswerId(1L).question(q).displaySnapshot("{}").build()
        ));
        when(attemptPaperFactory.read(eq("{}"), eq(com.examprep.dto.attempt.Snapshots.DisplayQuestion.class)))
                .thenReturn(new com.examprep.dto.attempt.Snapshots.DisplayQuestion(5L, 1, "SINGLE_CHOICE", "Q5", List.of(), null, null, null));

        com.examprep.dto.student.ContestStartResponseDto started = contestService.startContest(3L, 10L);
        assertEquals(88L, started.getAttemptId());
        assertEquals(1, started.getQuestions().size());
    }

    @Test
    @DisplayName("[Normal] getContestResult & listContestHistory - returns rewards and executes filters")
    @SuppressWarnings("unchecked")
    void getContestResultAndHistory_whenEndedWithRewards_shouldReturnRewardsAndInvokeSpecs() {
        Instant past = Instant.now().minusSeconds(3600);
        Contest rewarded = Contest.builder().contestId(5L).title("Finals").status("REWARDED")
                .startTime(past.minusSeconds(7200)).endTime(past).durationMinutes(60).build();
        ContestParticipant p = ContestParticipant.builder()
                .participantId(30L).contest(rewarded).rank(1).score(new BigDecimal("95.0"))
                .rewardGrantedAt(past).rewardClaimed(false).certificateUrl("https://cert/1").build();
        com.examprep.entities.Discount disc = com.examprep.entities.Discount.builder()
                .discountId(7L).discountType("PERCENT").percent(BigDecimal.TEN).build();
        ContestReward rew = ContestReward.builder().rewardId(11L).contest(rewarded).rankPosition(1)
                .rewardType("VOUCHER").name("Top 1").discount(disc).claimed(false).build();

        when(contestRepository.findLive(5L)).thenReturn(Optional.of(rewarded));
        when(participantRepository.findByContest_ContestIdAndUser_UserId(5L, 10L)).thenReturn(Optional.of(p));
        when(participantRepository.countByContest_ContestId(5L)).thenReturn(20L);
        when(rewardRepository.findByContest_ContestId(5L)).thenReturn(List.of(rew));

        com.examprep.dto.student.ContestResultDto result = contestService.getContestResult(5L, 10L);
        assertEquals(1, result.getRank());
        assertEquals(1, result.getRewards().size());
        assertTrue(result.getRewards().get(0).isClaimable());
        assertTrue(result.getRewards().get(0).getValue().contains("10%"));

        when(contestRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(org.springframework.data.domain.Page.empty());
        when(participantRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(org.springframework.data.domain.Page.empty());

        org.mockito.ArgumentCaptor<org.springframework.data.jpa.domain.Specification<Contest>> cSpecCap =
                org.mockito.ArgumentCaptor.forClass(org.springframework.data.jpa.domain.Specification.class);
        org.mockito.ArgumentCaptor<org.springframework.data.jpa.domain.Specification<ContestParticipant>> pSpecCap =
                org.mockito.ArgumentCaptor.forClass(org.springframework.data.jpa.domain.Specification.class);

        contestService.listContests("ENDED", 2L, past.minusSeconds(100), past, 0, 10, 10L);
        contestService.listContestHistory(2L, past.minusSeconds(100), past, 0, 10, 10L);

        verify(contestRepository).findAll(cSpecCap.capture(), any(org.springframework.data.domain.Pageable.class));
        verify(participantRepository).findAll(pSpecCap.capture(), any(org.springframework.data.domain.Pageable.class));

        jakarta.persistence.criteria.Root<Contest> cRoot = mock(jakarta.persistence.criteria.Root.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        jakarta.persistence.criteria.Root<ContestParticipant> pRoot = mock(jakarta.persistence.criteria.Root.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        jakarta.persistence.criteria.CriteriaQuery<?> q = mock(jakarta.persistence.criteria.CriteriaQuery.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        jakarta.persistence.criteria.CriteriaBuilder cb = mock(jakarta.persistence.criteria.CriteriaBuilder.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        when(cb.and(any(jakarta.persistence.criteria.Predicate[].class))).thenReturn(mock(jakarta.persistence.criteria.Predicate.class));
        assertNotNull(cSpecCap.getValue().toPredicate(cRoot, q, cb));
        assertNotNull(pSpecCap.getValue().toPredicate(pRoot, q, cb));
    }
}
