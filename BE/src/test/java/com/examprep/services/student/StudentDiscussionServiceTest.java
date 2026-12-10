package com.examprep.services.student;

import com.examprep.dto.student.CreateDiscussionRequestDto;
import com.examprep.dto.student.DiscussionDetailDto;
import com.examprep.dto.student.DiscussionItemDto;
import com.examprep.entities.*;
import com.examprep.exceptions.BadRequestException;
import com.examprep.exceptions.ForbiddenException;
import com.examprep.exceptions.ResourceNotFoundException;
import com.examprep.repositories.*;
import com.examprep.services.CommunityHelper;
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
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StudentDiscussionServiceTest {

    @Mock
    private DiscussionRepository discussionRepository;
    @Mock
    private DiscussionCommentRepository commentRepository;
    @Mock
    private DiscussionUpvoteRepository upvoteRepository;
    @Mock
    private DiscussionBookmarkRepository bookmarkRepository;
    @Mock
    private EnrollmentRepository enrollmentRepository;
    @Mock
    private DiscussionReportRepository reportRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private CommunityHelper communityHelper;

    @InjectMocks
    private StudentDiscussionServiceImpl discussionService;

    private User author;
    private Discussion discussion1;

    @BeforeEach
    void setUp() {
        author = User.builder().userId(200L).fullName("Author User").avatarUrl("http://avatar").roleName("STUDENT").build();
        discussion1 = Discussion.builder()
                .discussionId(1L)
                .user(author)
                .title("Discussion Title")
                .content("Discussion Content")
                .tag("question")
                .isAnonymous(false)
                .status("OPEN")
                .isPinned(false)
                .commentCount(2)
                .upvoteCount(5)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
    }

    @Test
    void listDiscussions_batchUpvotes() {
        Page<Discussion> page = new PageImpl<>(List.of(discussion1));
        when(discussionRepository.findAllDiscussions(eq("question"), eq(""), eq("latest"), any())).thenReturn(page);
        when(upvoteRepository.findUpvotedDiscussionIds(eq(200L), eq(List.of(1L)))).thenReturn(List.of(1L));

        Page<DiscussionItemDto> res = discussionService.listDiscussions(
                "PUBLIC", "question", null, null, "", "latest", 0, 10, 200L);

        assertNotNull(res);
        assertEquals(1, res.getTotalElements());
        DiscussionItemDto item = res.getContent().get(0);
        assertEquals(1L, item.getDiscussionId());
        assertTrue(item.isUpvoted());
        assertTrue(item.isAuthor());
        verify(upvoteRepository, times(1)).findUpvotedDiscussionIds(eq(200L), any());
    }

    @Test
    void listMineDiscussions_appliesOwnerAndStatusFilters() {
        Page<Discussion> page = new PageImpl<>(List.of(discussion1));
        when(discussionRepository.findMineDiscussions(
                eq(200L), eq("question"), eq("REJECTED"), eq("CLOSED"),
                eq("dependency"), eq("latest"), any())).thenReturn(page);
        when(upvoteRepository.findUpvotedDiscussionIds(eq(200L), eq(List.of(1L)))).thenReturn(List.of());

        Page<DiscussionItemDto> result = discussionService.listDiscussions(
                "MINE", "question", "REJECTED", "CLOSED", "dependency", "latest", 0, 10, 200L);

        assertEquals(1, result.getTotalElements());
        verify(discussionRepository).findMineDiscussions(
                eq(200L), eq("question"), eq("REJECTED"), eq("CLOSED"),
                eq("dependency"), eq("latest"), any());
    }

    @Test
    void listMineDiscussions_requiresAuthentication() {
        assertThrows(ForbiddenException.class, () -> discussionService.listDiscussions(
                "MINE", "ALL", "ALL", "ALL", null, "latest", 0, 10, null));
        verifyNoInteractions(discussionRepository);
    }

    @Test
    void listTips_batchUpvotes() {
        discussion1.setTag("tip");
        Page<Discussion> page = new PageImpl<>(List.of(discussion1));
        when(discussionRepository.findDiscussions(eq("tip"), isNull(), eq("latest"), any())).thenReturn(page);
        when(upvoteRepository.findUpvotedDiscussionIds(eq(200L), eq(List.of(1L)))).thenReturn(List.of());

        Page<DiscussionItemDto> res = discussionService.listTips(0, 10, 200L);

        assertNotNull(res);
        assertEquals(1, res.getTotalElements());
        DiscussionItemDto item = res.getContent().get(0);
        assertEquals("tip", item.getTag());
        assertFalse(item.isUpvoted());
    }

    @Test
    void getDiscussionDetail_success_authorMatches() {
        when(discussionRepository.findById(1L)).thenReturn(Optional.of(discussion1));
        discussion1.setApprovalStatus(Discussion.APPROVAL_APPROVED);
        when(upvoteRepository.existsByDiscussion_DiscussionIdAndUser_UserId(1L, 200L)).thenReturn(true);
        when(bookmarkRepository.existsByDiscussion_DiscussionIdAndUser_UserId(1L, 200L)).thenReturn(false);
        when(commentRepository.findLatestCommentsByDiscussionId(eq(1L), any())).thenReturn(List.of());

        DiscussionDetailDto dto = discussionService.getDiscussionDetail(1L, 200L);

        assertNotNull(dto);
        assertEquals(1L, dto.getDiscussionId());
        assertTrue(dto.isUpvoted());
        assertFalse(dto.isBookmarked());
        assertTrue(dto.isAuthor()); // Verified: author ID 200 matches caller ID 200
    }

    @Test
    void toggleUpvote_addAndRemove() {
        when(discussionRepository.findById(1L)).thenReturn(Optional.of(discussion1));
        discussion1.setApprovalStatus(Discussion.APPROVAL_APPROVED);
        DiscussionUpvote upvote = DiscussionUpvote.builder().discussion(discussion1).user(author).build();
        when(upvoteRepository.findByDiscussion_DiscussionIdAndUser_UserId(1L, 200L)).thenReturn(Optional.of(upvote));

        Map<String, Object> res = discussionService.toggleUpvote(1L, 200L);

        assertNotNull(res);
        assertEquals(false, res.get("isUpvoted"));
        assertEquals(4, res.get("upvoteCount"));
        verify(upvoteRepository).delete(upvote);
    }

    @Test
    void updateDiscussion_close_returnsIsClosedTrue() {
        when(discussionRepository.findById(1L)).thenReturn(Optional.of(discussion1));
        discussion1.setApprovalStatus(Discussion.APPROVAL_APPROVED);
        when(discussionRepository.save(any(Discussion.class))).thenAnswer(inv -> inv.getArgument(0));

        com.examprep.dto.student.UpdateDiscussionRequestDto req = new com.examprep.dto.student.UpdateDiscussionRequestDto(true);
        DiscussionItemDto dto = discussionService.updateDiscussion(1L, req, 200L);

        assertNotNull(dto);
        assertTrue(dto.isClosed());
        assertEquals(Discussion.STATUS_CLOSED, discussion1.getStatus());
    }

    @Test
    void updateDiscussion_reopen_setsStatusOpenAndIsClosedFalse() {
        discussion1.setApprovalStatus(Discussion.APPROVAL_APPROVED);
        discussion1.setStatus(Discussion.STATUS_CLOSED);
        when(discussionRepository.findById(1L)).thenReturn(Optional.of(discussion1));
        when(discussionRepository.save(any(Discussion.class))).thenAnswer(inv -> inv.getArgument(0));

        com.examprep.dto.student.UpdateDiscussionRequestDto req = new com.examprep.dto.student.UpdateDiscussionRequestDto(false);
        DiscussionItemDto dto = discussionService.updateDiscussion(1L, req, 200L);

        assertNotNull(dto);
        assertFalse(dto.isClosed());
        assertEquals(Discussion.STATUS_OPEN, discussion1.getStatus());
    }

    @Test
    void updateDiscussion_hiddenDiscussion_isBlockedForAuthor() {
        discussion1.setApprovalStatus(Discussion.APPROVAL_APPROVED);
        discussion1.setStatus("HIDDEN");
        when(discussionRepository.findById(1L)).thenReturn(Optional.of(discussion1));

        assertThrows(BadRequestException.class, () -> discussionService.updateDiscussion(
                1L, new com.examprep.dto.student.UpdateDiscussionRequestDto(false), 200L));
        verify(discussionRepository, never()).save(any(Discussion.class));
    }

    @Test
    void createDiscussion_asStudent_setsPendingApproval() {
        when(enrollmentRepository.existsByUser_UserIdAndStatus(200L, "ACTIVE")).thenReturn(true);
        when(userRepository.findById(200L)).thenReturn(Optional.of(author));
        when(discussionRepository.save(any(Discussion.class))).thenAnswer(inv -> inv.getArgument(0));

        CreateDiscussionRequestDto req = CreateDiscussionRequestDto.builder()
                .title("New Student Question")
                .content("Need help with Java")
                .tag("question")
                .imageUrl("https://image.url/photo.png")
                .build();

        DiscussionItemDto dto = discussionService.createDiscussion(req, 200L);

        assertNotNull(dto);
        assertEquals("PENDING", dto.getApprovalStatus());
        assertEquals("https://image.url/photo.png", dto.getImageUrl());
    }

    @Test
    void createComment_report_and_bookmark_workProperly() {
        discussion1.setApprovalStatus(Discussion.APPROVAL_APPROVED);
        when(discussionRepository.findById(1L)).thenReturn(Optional.of(discussion1));
        when(enrollmentRepository.existsByUser_UserIdAndStatus(200L, "ACTIVE")).thenReturn(true);
        when(userRepository.findById(200L)).thenReturn(Optional.of(author));
        when(commentRepository.save(any(DiscussionComment.class))).thenAnswer(inv -> {
            DiscussionComment c = inv.getArgument(0);
            c.setCommentId(55L);
            return c;
        });

        com.examprep.dto.student.CreateCommentRequestDto cReq =
                com.examprep.dto.student.CreateCommentRequestDto.builder()
                        .content("Helpful answer").isAnonymous(false).build();
        DiscussionDetailDto.CommentDto commentDto = discussionService.createComment(1L, cReq, 200L);
        assertEquals(55L, commentDto.getCommentId());

        when(reportRepository.existsByReporter_UserIdAndDiscussion_DiscussionIdAndCommentIsNullAndStatus(
                200L, 1L, DiscussionReport.STATUS_PENDING)).thenReturn(false);
        discussionService.reportDiscussion(1L, new com.examprep.dto.student.CreateReportRequestDto("Spam post"), 200L);
        verify(reportRepository).save(any(DiscussionReport.class));

        when(bookmarkRepository.findByDiscussion_DiscussionIdAndUser_UserId(1L, 200L)).thenReturn(Optional.empty());
        Map<String, Object> bm = discussionService.toggleBookmark(1L, 200L);
        assertTrue((Boolean) bm.get("isBookmarked"));

        when(upvoteRepository.findByDiscussion_DiscussionIdAndUser_UserId(1L, 200L)).thenReturn(Optional.empty());
        Map<String, Object> uv = discussionService.toggleUpvote(1L, 200L);
        assertTrue((Boolean) uv.get("isUpvoted"));
    }

    @Test
    @org.junit.jupiter.api.DisplayName("[Normal] reportComment & listBookmarkedDiscussions - reports comment and lists bookmarked discussions")
    void reportCommentAndListBookmarks_whenValid_shouldSaveReportAndReturnPage() {
        DiscussionComment comment = DiscussionComment.builder().commentId(55L).discussion(discussion1)
                .user(author).content("Bad comment").build();
        discussion1.setApprovalStatus(Discussion.APPROVAL_APPROVED);
        when(discussionRepository.findById(1L)).thenReturn(Optional.of(discussion1));
        when(commentRepository.findById(55L)).thenReturn(Optional.of(comment));
        when(enrollmentRepository.existsByUser_UserIdAndStatus(200L, "ACTIVE")).thenReturn(true);
        when(userRepository.findById(200L)).thenReturn(Optional.of(author));
        when(reportRepository.existsByReporter_UserIdAndComment_CommentIdAndStatus(
                200L, 55L, DiscussionReport.STATUS_PENDING)).thenReturn(false);

        discussionService.reportComment(1L, 55L, new com.examprep.dto.student.CreateReportRequestDto("Off-topic"), 200L);
        verify(reportRepository).save(any(DiscussionReport.class));

        when(discussionRepository.findBookmarkedByUser(eq(200L), any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of()));
        assertTrue(discussionService.listBookmarkedDiscussions(0, 10, 200L).getContent().isEmpty());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("[Normal] resubmitDiscussion - resets rejected discussion back to PENDING")
    void resubmitDiscussion_whenRejectedByAuthor_shouldResetToPending() {
        discussion1.setApprovalStatus(Discussion.APPROVAL_REJECTED);
        discussion1.setRejectionReason("Needs detail");
        when(discussionRepository.findById(1L)).thenReturn(Optional.of(discussion1));
        when(discussionRepository.save(any(Discussion.class))).thenAnswer(inv -> inv.getArgument(0));

        com.examprep.dto.student.ResubmitDiscussionRequestDto req =
                com.examprep.dto.student.ResubmitDiscussionRequestDto.builder()
                        .title("Updated Title").content("Updated detailed content").tag("QUESTION").build();
        DiscussionItemDto dto = discussionService.resubmitDiscussion(1L, req, 200L);
        assertEquals("Updated Title", dto.getTitle());
        assertEquals(Discussion.APPROVAL_PENDING, discussion1.getApprovalStatus());
        assertNull(discussion1.getRejectionReason());
    }
}
