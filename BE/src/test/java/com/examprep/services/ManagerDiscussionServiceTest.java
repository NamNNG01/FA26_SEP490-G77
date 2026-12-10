package com.examprep.services;

import com.examprep.dto.discussion.DiscussionManagerDtos;
import com.examprep.dto.student.DiscussionDetailDto;
import com.examprep.dto.student.DiscussionItemDto;
import com.examprep.entities.Discussion;
import com.examprep.entities.DiscussionComment;
import com.examprep.entities.User;
import com.examprep.exceptions.ForbiddenException;
import com.examprep.exceptions.ResourceNotFoundException;
import com.examprep.repositories.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ManagerDiscussionServiceTest {

    @Mock
    private DiscussionRepository discussionRepository;
    @Mock
    private DiscussionCommentRepository commentRepository;
    @Mock
    private DiscussionReportRepository reportRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private CommunityHelper communityHelper;

    @InjectMocks
    private ManagerDiscussionServiceImpl managerDiscussionService;

    private User manager;
    private User student;
    private Discussion discussion;
    private DiscussionComment comment;

    @BeforeEach
    void setUp() {
        manager = User.builder().userId(10L).fullName("Admin User").roleName(User.ROLE_ADMIN).build();
        student = User.builder().userId(20L).fullName("Student User").roleName(User.ROLE_STUDENT).build();
        discussion = Discussion.builder()
                .discussionId(1L)
                .user(student)
                .title("Student Question")
                .content("Question Content")
                .tag("question")
                .status(Discussion.STATUS_OPEN)
                .approvalStatus(Discussion.APPROVAL_PENDING)
                .isPinned(false)
                .commentCount(1)
                .upvoteCount(0)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();

        comment = DiscussionComment.builder()
                .commentId(5L)
                .discussion(discussion)
                .user(student)
                .content("Inappropriate comment")
                .status(DiscussionComment.STATUS_VISIBLE)
                .createdAt(Instant.now())
                .build();
    }

    @Test
    void createDiscussion_asManager_autoApproved() {
        when(userRepository.findById(10L)).thenReturn(Optional.of(manager));
        when(discussionRepository.save(any(Discussion.class))).thenAnswer(inv -> inv.getArgument(0));

        DiscussionManagerDtos.CreateDiscussionRequest req = DiscussionManagerDtos.CreateDiscussionRequest.builder()
                .title("Class Announcement")
                .content("Exam is on Monday")
                .tag("announcement")
                .imageUrl("https://images.com/schedule.png")
                .isPinned(true)
                .build();

        DiscussionDetailDto res = managerDiscussionService.createDiscussion(req, 10L);

        assertNotNull(res);
        assertEquals("Class Announcement", res.getTitle());
        assertEquals(Discussion.APPROVAL_APPROVED, res.getApprovalStatus());
        assertTrue(res.isPinned());
        assertEquals("https://images.com/schedule.png", res.getImageUrl());
    }

    @Test
    void createDiscussion_asCourseManager_throwsForbidden() {
        User cmUser = User.builder().userId(98L).fullName("Course Manager").roleName(User.ROLE_COURSE_MANAGER).build();
        when(userRepository.findById(98L)).thenReturn(Optional.of(cmUser));
        DiscussionManagerDtos.CreateDiscussionRequest req = DiscussionManagerDtos.CreateDiscussionRequest.builder()
                .title("Test")
                .content("Content")
                .build();

        assertThrows(ForbiddenException.class, () -> managerDiscussionService.createDiscussion(req, 98L));
    }

    @Test
    void createDiscussion_notCourseManager_throwsForbidden() {
        User otherUser = User.builder().userId(99L).fullName("Other User").roleName(User.ROLE_STUDENT).build();
        when(userRepository.findById(99L)).thenReturn(Optional.of(otherUser));
        DiscussionManagerDtos.CreateDiscussionRequest req = DiscussionManagerDtos.CreateDiscussionRequest.builder()
                .title("Test")
                .content("Content")
                .build();

        assertThrows(ForbiddenException.class, () -> managerDiscussionService.createDiscussion(req, 99L));
    }

    @Test
    void listDiscussions_success() {
        when(userRepository.findById(10L)).thenReturn(Optional.of(manager));
        Page<Discussion> page = new PageImpl<>(List.of(discussion));
        when(discussionRepository.findDiscussionsForAdmin(eq("PENDING"), isNull(), isNull(), isNull(), eq(""), eq("oldest"), any())).thenReturn(page);

        Page<DiscussionItemDto> res = managerDiscussionService.listDiscussions("PENDING", null, null, null, "", "oldest", 0, 20, 10L);

        assertNotNull(res);
        assertEquals(1, res.getTotalElements());
        assertEquals(1L, res.getContent().get(0).getDiscussionId());
    }

    @Test
    void approveDiscussion_success() {
        when(discussionRepository.findById(1L)).thenReturn(Optional.of(discussion));
        when(userRepository.findById(10L)).thenReturn(Optional.of(manager));
        when(discussionRepository.save(any(Discussion.class))).thenAnswer(inv -> inv.getArgument(0));

        DiscussionItemDto res = managerDiscussionService.approveDiscussion(1L, 10L);

        assertNotNull(res);
        assertEquals(Discussion.APPROVAL_APPROVED, res.getApprovalStatus());
        assertEquals(Discussion.APPROVAL_APPROVED, discussion.getApprovalStatus());
        assertEquals(manager, discussion.getReviewedBy());
        assertNotNull(discussion.getReviewedAt());
    }

    @Test
    void rejectDiscussion_success() {
        when(discussionRepository.findById(1L)).thenReturn(Optional.of(discussion));
        when(userRepository.findById(10L)).thenReturn(Optional.of(manager));
        when(discussionRepository.save(any(Discussion.class))).thenAnswer(inv -> inv.getArgument(0));

        DiscussionManagerDtos.RejectDiscussionRequest req = new DiscussionManagerDtos.RejectDiscussionRequest("Not relevant");
        DiscussionItemDto res = managerDiscussionService.rejectDiscussion(1L, req, 10L);

        assertNotNull(res);
        assertEquals(Discussion.APPROVAL_REJECTED, res.getApprovalStatus());
        assertEquals("Not relevant", discussion.getRejectionReason());
    }

    @Test
    void updatePin_success() {
        when(discussionRepository.findById(1L)).thenReturn(Optional.of(discussion));
        discussion.setApprovalStatus(Discussion.APPROVAL_APPROVED);
        when(userRepository.findById(10L)).thenReturn(Optional.of(manager));
        when(discussionRepository.save(any(Discussion.class))).thenAnswer(inv -> inv.getArgument(0));

        DiscussionManagerDtos.UpdatePinRequest req = new DiscussionManagerDtos.UpdatePinRequest(true);
        DiscussionItemDto res = managerDiscussionService.updatePin(1L, req, 10L);

        assertNotNull(res);
        assertTrue(res.isPinned());
        assertTrue(discussion.getIsPinned());
    }

    @Test
    void hideDiscussion_success() {
        when(discussionRepository.findById(1L)).thenReturn(Optional.of(discussion));
        when(userRepository.findById(10L)).thenReturn(Optional.of(manager));
        when(discussionRepository.save(any(Discussion.class))).thenAnswer(inv -> inv.getArgument(0));

        DiscussionItemDto result = managerDiscussionService.hideDiscussion(1L, 10L);

        assertEquals(Discussion.STATUS_HIDDEN, result.getStatus());
        assertEquals(Discussion.STATUS_HIDDEN, discussion.getStatus());
        assertFalse(result.isClosed());
        assertFalse(discussion.getIsPinned());
        verify(discussionRepository).save(discussion);
    }

    @Test
    void restoreDiscussion_success() {
        discussion.setStatus(Discussion.STATUS_HIDDEN);
        when(discussionRepository.findById(1L)).thenReturn(Optional.of(discussion));
        when(userRepository.findById(10L)).thenReturn(Optional.of(manager));
        when(discussionRepository.save(any(Discussion.class))).thenAnswer(inv -> inv.getArgument(0));

        DiscussionItemDto result = managerDiscussionService.restoreDiscussion(1L, 10L);

        assertEquals(Discussion.STATUS_OPEN, result.getStatus());
        assertEquals(Discussion.STATUS_OPEN, discussion.getStatus());
        assertFalse(result.isClosed());
        verify(discussionRepository).save(discussion);
    }

    @Test
    void updateCommentStatus_hide_success() {
        when(commentRepository.findById(5L)).thenReturn(Optional.of(comment));
        when(userRepository.findById(10L)).thenReturn(Optional.of(manager));
        when(commentRepository.save(any(DiscussionComment.class))).thenAnswer(inv -> inv.getArgument(0));

        DiscussionManagerDtos.UpdateCommentStatusRequest req = new DiscussionManagerDtos.UpdateCommentStatusRequest("HIDDEN", "Spam comment");
        DiscussionDetailDto.CommentDto res = managerDiscussionService.updateCommentStatus(5L, req, 10L);

        assertNotNull(res);
        assertEquals("HIDDEN", res.getStatus());
        assertEquals("HIDDEN", comment.getStatus());
        assertEquals(manager, comment.getHiddenBy());
        assertEquals("Spam comment", comment.getHiddenReason());
    }

    @Test
    void deleteComment_decrementsCount() {
        when(commentRepository.findById(5L)).thenReturn(Optional.of(comment));
        when(userRepository.findById(10L)).thenReturn(Optional.of(manager));
        managerDiscussionService.deleteComment(5L, 10L);

        verify(commentRepository).delete(comment);
        assertEquals(0, discussion.getCommentCount());
        verify(discussionRepository).save(discussion);
    }

    @Test
    void bulkApproveReject_muteUnmute_and_reports_workProperly() {
        when(userRepository.findById(10L)).thenReturn(Optional.of(manager));
        when(userRepository.findById(20L)).thenReturn(Optional.of(student));
        when(discussionRepository.findAllById(List.of(1L))).thenReturn(List.of(discussion));
        when(discussionRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));

        assertEquals(1, managerDiscussionService.bulkApproveDiscussions(List.of(1L), 10L));
        discussion.setApprovalStatus(Discussion.APPROVAL_PENDING);
        assertEquals(1, managerDiscussionService.bulkRejectDiscussions(List.of(1L), "Off topic", 10L));

        when(discussionRepository.countByApprovalStatus(Discussion.APPROVAL_PENDING)).thenReturn(2L);
        when(reportRepository.countByStatus("PENDING")).thenReturn(3L);
        assertEquals(2L, managerDiscussionService.getModerationSummary(10L).getPendingDiscussionsCount());

        managerDiscussionService.muteUser(20L, new DiscussionManagerDtos.MuteUserRequest(7, "Spam"), 10L);
        assertNotNull(student.getCommunityMutedUntil());
        managerDiscussionService.unmuteUser(20L, 10L);
        assertNull(student.getCommunityMutedUntil());

        com.examprep.entities.DiscussionReport rep = com.examprep.entities.DiscussionReport.builder()
                .reportId(99L).discussion(discussion).reporter(student).reason("SPAM").status("PENDING").build();
        when(reportRepository.findByStatusFilter(eq("PENDING"), any())).thenReturn(new PageImpl<>(List.of(rep)));
        assertEquals(1, managerDiscussionService.listReports("PENDING", 0, 10, 10L).getTotalElements());

        when(reportRepository.findById(99L)).thenReturn(Optional.of(rep));
        when(reportRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        DiscussionManagerDtos.DiscussionReportItemDto resolved = managerDiscussionService.resolveReport(
                99L, new DiscussionManagerDtos.ResolveReportRequest("DISMISS", "Not spam"), 10L);
        assertEquals("DISMISSED", resolved.getStatus());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("[Normal] resolveReport - HIDE_AND_RESOLVE hides reported comment and discussion")
    void resolveReport_whenHideAndResolve_shouldHideCommentAndDiscussion() {
        User admin = User.builder().userId(10L).fullName("Admin").roleName(User.ROLE_ADMIN).build();
        User student = User.builder().userId(20L).fullName("Student").roleName(User.ROLE_STUDENT).build();
        Discussion discussion = Discussion.builder().discussionId(1L).user(student).title("T").content("C")
                .status("ACTIVE").approvalStatus(Discussion.APPROVAL_APPROVED).commentCount(2).build();
        com.examprep.entities.DiscussionComment comment = com.examprep.entities.DiscussionComment.builder()
                .commentId(5L).discussion(discussion).user(student).content("Bad").status("ACTIVE").build();

        com.examprep.entities.DiscussionReport commentRep = com.examprep.entities.DiscussionReport.builder()
                .reportId(101L).targetType(com.examprep.entities.DiscussionReport.TARGET_COMMENT)
                .discussion(discussion).comment(comment).reporter(student).reason("ABUSE").status("PENDING").build();
        com.examprep.entities.DiscussionReport postRep = com.examprep.entities.DiscussionReport.builder()
                .reportId(102L).targetType(com.examprep.entities.DiscussionReport.TARGET_DISCUSSION)
                .discussion(discussion).reporter(student).reason("SPAM").status("PENDING").build();

        when(userRepository.findById(10L)).thenReturn(Optional.of(admin));
        when(reportRepository.findById(101L)).thenReturn(Optional.of(commentRep));
        when(reportRepository.findById(102L)).thenReturn(Optional.of(postRep));
        when(reportRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        DiscussionManagerDtos.DiscussionReportItemDto r1 = managerDiscussionService.resolveReport(
                101L, new DiscussionManagerDtos.ResolveReportRequest("HIDE_AND_RESOLVE", "Removed"), 10L);
        assertEquals("RESOLVED", r1.getStatus());
        assertEquals(1, discussion.getCommentCount());

        DiscussionManagerDtos.DiscussionReportItemDto r2 = managerDiscussionService.resolveReport(
                102L, new DiscussionManagerDtos.ResolveReportRequest("HIDE_AND_RESOLVE", "Spam post"), 10L);
        assertEquals("RESOLVED", r2.getStatus());
        assertEquals(Discussion.STATUS_HIDDEN, discussion.getStatus());
    }
}
