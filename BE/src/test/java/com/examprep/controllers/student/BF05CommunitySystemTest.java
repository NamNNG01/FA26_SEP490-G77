package com.examprep.controllers.student;

import com.examprep.entities.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import static com.examprep.controllers.student.Fixtures.as;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * BF-05 Community System Tests (ST-BF05-01 .. ST-BF05-22).
 * Executes end-to-end API flows for Discussions, Admin Moderation, Reports, Mute, and Community Flashcard Decks.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class BF05CommunitySystemTest {

    @Autowired MockMvc mvc;
    @Autowired EntityManager em;
    @Autowired ObjectMapper json;

    Fixtures f;
    User admin, manager, student1, student2, unenrolled;
    Course course;

    @BeforeEach
    void setUp() {
        f = new Fixtures(em);
        admin = f.account(User.ROLE_ADMIN);
        manager = f.account(User.ROLE_COURSE_MANAGER);
        student1 = f.account(User.ROLE_STUDENT);
        student2 = f.account(User.ROLE_STUDENT);
        unenrolled = f.account(User.ROLE_STUDENT);
        course = f.course(manager);
        f.enroll(student1, course);
        f.enroll(student2, course);
        em.flush();
    }

    private ResultActions send(MockHttpServletRequestBuilder req, User actor, String body) throws Exception {
        return mvc.perform(req.with(as(actor)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private long createPost(User actor, String title, String content, String tag, String imageUrl, boolean anon) throws Exception {
        String img = imageUrl == null ? "null" : "\"" + imageUrl + "\"";
        String body = "{\"title\":\"" + title + "\",\"content\":\"" + content + "\",\"tag\":\"" + tag
                + "\",\"imageUrl\":" + img + ",\"isAnonymous\":" + anon + "}";
        String res = send(post("/api/v1/student/discussions"), actor, body)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(res).path("data").path("discussionId").asLong();
    }

    private long createDeckWithCard(User owner, String title) throws Exception {
        String res = send(post("/api/v1/student/decks"), owner,
                "{\"title\":\"" + title + "\",\"mode\":\"FLASHCARD\",\"courseId\":" + course.getCourseId() + "}")
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long deckId = json.readTree(res).path("data").path("deckId").asLong();
        send(post("/api/v1/student/decks/" + deckId + "/cards"), owner,
                "{\"frontText\":\"Encapsulation\",\"backText\":\"Bundling data and methods\"}")
                .andExpect(status().isCreated());
        return deckId;
    }

    @Test
    void stBf05_01_cleanStudentPostAutoApproved() throws Exception {
        String res = send(post("/api/v1/student/discussions"), student1,
                "{\"title\":\"[BF05] Time management tip\",\"content\":\"Always allocate 2 minutes per MCQ and flag hard ones.\",\"tag\":\"tip\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.approvalStatus").value("APPROVED"))
                .andExpect(jsonPath("$.data.status").value("OPEN"))
                .andReturn().getResponse().getContentAsString();
        long id = json.readTree(res).path("data").path("discussionId").asLong();

        mvc.perform(get("/api/v1/student/tips").with(as(student2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[*].discussionId", hasItem((int) id)));
    }

    @Test
    void stBf05_02_postWithImageOrBlockedKeywordQueuedPending() throws Exception {
        String res = send(post("/api/v1/student/discussions"), student1,
                "{\"title\":\"[BF05] Screenshot question\",\"content\":\"Check https://example.com for details\",\"tag\":\"question\",\"imageUrl\":\"https://cdn.example.com/img.png\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.approvalStatus").value("PENDING"))
                .andReturn().getResponse().getContentAsString();
        long id = json.readTree(res).path("data").path("discussionId").asLong();

        mvc.perform(get("/api/v1/student/discussions?scope=PUBLIC").with(as(student2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[*].discussionId", not(hasItem((int) id))));

        mvc.perform(get("/api/v1/admin/discussions?approvalStatus=PENDING").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[*].discussionId", hasItem((int) id)));
    }

    @Test
    void stBf05_03_adminApprovesPendingPostAndPublishesToFeed() throws Exception {
        long id = createPost(student1, "[BF05] Pending post", "Please check https://example.com", "question", null, false);

        mvc.perform(post("/api/v1/admin/discussions/" + id + "/approve").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.approvalStatus").value("APPROVED"));

        mvc.perform(get("/api/v1/student/discussions?scope=PUBLIC&search=Pending post").with(as(student2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[*].discussionId", hasItem((int) id)));
    }

    @Test
    void stBf05_04_adminRejectsPendingPostWithReason() throws Exception {
        long id = createPost(student1, "[BF05] Promo post", "Best casino deal here", "question", null, false);

        send(post("/api/v1/admin/discussions/" + id + "/reject"), admin, "{\"reason\":\"\"}")
                .andExpect(status().isBadRequest());

        send(post("/api/v1/admin/discussions/" + id + "/reject"), admin, "{\"reason\":\"Off-topic promotional content\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.approvalStatus").value("REJECTED"));

        mvc.perform(get("/api/v1/student/discussions/" + id).with(as(student1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rejectionReason").value("Off-topic promotional content"));

        mvc.perform(get("/api/v1/student/discussions/" + id).with(as(student2)))
                .andExpect(status().isNotFound());
    }

    @Test
    void stBf05_05_studentViewsOwnPendingAndRejectedInMineScopeOnly() throws Exception {
        long pendingId = createPost(student1, "[BF05] My Pending", "Visit https://example.com", "question", null, false);
        long rejectedId = createPost(student1, "[BF05] My Rejected", "Visit https://example.com/2", "question", null, false);
        send(post("/api/v1/admin/discussions/" + rejectedId + "/reject"), admin, "{\"reason\":\"Spam link\"}")
                .andExpect(status().isOk());

        mvc.perform(get("/api/v1/student/discussions?scope=MINE").with(as(student1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[*].discussionId", hasItems((int) pendingId, (int) rejectedId)));

        mvc.perform(get("/api/v1/student/discussions?scope=PUBLIC").with(as(student2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[*].discussionId", not(hasItem((int) pendingId))))
                .andExpect(jsonPath("$.data.content[*].discussionId", not(hasItem((int) rejectedId))));
    }

    @Test
    void stBf05_06_studentEditsAndResubmitsRejectedPost() throws Exception {
        long id = createPost(student1, "[BF05] Bad title", "See https://bad.link", "question", null, false);
        send(post("/api/v1/admin/discussions/" + id + "/reject"), admin, "{\"reason\":\"Contains link\"}")
                .andExpect(status().isOk());

        // Non-author gets 403
        send(put("/api/v1/student/discussions/" + id + "/resubmit"), student2,
                "{\"title\":\"Fixed\",\"content\":\"Clean study question\",\"tag\":\"question\"}")
                .andExpect(status().isForbidden());

        // Author resubmits -> back to PENDING, rejectionReason cleared
        send(put("/api/v1/student/discussions/" + id + "/resubmit"), student1,
                "{\"title\":\"Fixed title\",\"content\":\"Clean study question without link\",\"tag\":\"question\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.approvalStatus").value("PENDING"))
                .andExpect(jsonPath("$.data.title").value("Fixed title"));

        mvc.perform(get("/api/v1/student/discussions/" + id).with(as(student1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rejectionReason").doesNotExist());
    }

    @Test
    void stBf05_07_enrollmentTagAndHourlyRateLimitValidation() throws Exception {
        // Unenrolled student -> 403
        send(post("/api/v1/student/discussions"), unenrolled,
                "{\"title\":\"No enrollment\",\"content\":\"Trying to post\",\"tag\":\"question\"}")
                .andExpect(status().isForbidden());

        // Student posting announcement -> 400
        send(post("/api/v1/student/discussions"), student1,
                "{\"title\":\"Fake notice\",\"content\":\"System maintenance\",\"tag\":\"announcement\"}")
                .andExpect(status().isBadRequest());

        // Rate limit: 3 posts/hour OK, 4th -> 400
        createPost(student1, "Post 1", "Body 1", "question", null, false);
        createPost(student1, "Post 2", "Body 2", "question", null, false);
        createPost(student1, "Post 3", "Body 3", "question", null, false);
        send(post("/api/v1/student/discussions"), student1,
                "{\"title\":\"Post 4\",\"content\":\"Body 4\",\"tag\":\"question\"}")
                .andExpect(status().isBadRequest());
    }

    @Test
    void stBf05_08_adminAnnouncementAndBulkApproveRejectAndRbac() throws Exception {
        // Course Manager cannot access admin discussion endpoints -> 403
        send(post("/api/v1/admin/discussions"), manager,
                "{\"title\":\"CM try\",\"content\":\"Not allowed\",\"tag\":\"announcement\"}")
                .andExpect(status().isForbidden());

        // Admin creates pinned announcement auto-approved
        send(post("/api/v1/admin/discussions"), admin,
                "{\"title\":\"[BF05] Exam Schedule\",\"content\":\"Final exam next week\",\"tag\":\"announcement\",\"isPinned\":true}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.approvalStatus").value("APPROVED"))
                .andExpect(jsonPath("$.data.isPinned").value(true));

        // Bulk approve & bulk reject
        long p1 = createPost(student1, "Bulk 1", "Check https://a.com", "question", null, false);
        long p2 = createPost(student1, "Bulk 2", "Check https://b.com", "question", null, false);
        long p3 = createPost(student2, "Bulk 3", "Check https://c.com", "question", null, false);

        send(post("/api/v1/admin/discussions/bulk-approve"), admin, "{\"discussionIds\":[" + p1 + "," + p2 + "]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.updatedCount").value(2));

        send(post("/api/v1/admin/discussions/bulk-reject"), admin,
                "{\"discussionIds\":[" + p3 + "],\"reason\":\"Bulk rejected\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.updatedCount").value(1));
    }

    @Test
    void stBf05_09_studentSearchUpvoteAndCommentAcrossAccounts() throws Exception {
        long id = createPost(student1, "[BF05] 100% Pass Strategy", "Practice daily and review mistakes.", "question", null, false);

        // Search with wildcard '%' properly escaped
        mvc.perform(get("/api/v1/student/discussions").param("scope", "PUBLIC").param("search", "100%").with(as(student2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[*].discussionId", hasItem((int) id)));

        // Upvote toggle +1 then 0
        mvc.perform(post("/api/v1/student/discussions/" + id + "/upvote").with(as(student2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.upvoteCount").value(1))
                .andExpect(jsonPath("$.data.isUpvoted").value(true));

        // Comment
        send(post("/api/v1/student/discussions/" + id + "/comments"), student2,
                "{\"content\":\"Very helpful tip!\",\"isAnonymous\":false}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.content").value("Very helpful tip!"));

        // Author sees updated upvoteCount and commentCount
        mvc.perform(get("/api/v1/student/discussions/" + id).with(as(student1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.upvoteCount").value(1))
                .andExpect(jsonPath("$.data.commentCount").value(1));
    }

    @Test
    void stBf05_10_bookmarkApprovedPostAndBlockReactionOnPending() throws Exception {
        long approvedId = createPost(student1, "[BF05] Bookmark me", "Useful formulas", "question", null, false);
        long pendingId = createPost(student1, "[BF05] Pending react", "Has https://link.test", "question", null, false);

        mvc.perform(post("/api/v1/student/discussions/" + approvedId + "/bookmark").with(as(student2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.isBookmarked").value(true));

        mvc.perform(get("/api/v1/student/discussions/bookmarked").with(as(student2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[*].discussionId", hasItem((int) approvedId)));

        // Reacting to pending post -> 400
        mvc.perform(post("/api/v1/student/discussions/" + pendingId + "/upvote").with(as(student1)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/student/discussions/" + pendingId + "/bookmark").with(as(student1)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void stBf05_11_authorClosesAndReopensDiscussionBlockingComments() throws Exception {
        long id = createPost(student1, "[BF05] Closable thread", "Solved soon", "question", null, false);

        // Non-author cannot close -> 403
        send(patch("/api/v1/student/discussions/" + id), student2, "{\"isClosed\":true}")
                .andExpect(status().isForbidden());

        // Author closes -> status CLOSED
        send(patch("/api/v1/student/discussions/" + id), student1, "{\"isClosed\":true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CLOSED"));

        // Comment on closed thread -> 409 Conflict
        send(post("/api/v1/student/discussions/" + id + "/comments"), student2, "{\"content\":\"Late reply\"}")
                .andExpect(status().isConflict());

        // Author reopens -> comment succeeds
        send(patch("/api/v1/student/discussions/" + id), student1, "{\"isClosed\":false}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("OPEN"));

        send(post("/api/v1/student/discussions/" + id + "/comments"), student2, "{\"content\":\"Now open!\"}")
                .andExpect(status().isCreated());
    }

    @Test
    void stBf05_12_anonymousPostAndCommentMaskAuthorIdentity() throws Exception {
        long id = createPost(student1, "[BF05] Anonymous Q", "Asking anonymously", "question", null, true);

        send(post("/api/v1/student/discussions/" + id + "/comments"), student2,
                "{\"content\":\"Anonymous answer\",\"isAnonymous\":true}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.author.userId").doesNotExist());

        mvc.perform(get("/api/v1/student/discussions/" + id).with(as(student2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.author.userId").doesNotExist())
                .andExpect(jsonPath("$.data.comments[0].author.userId").doesNotExist());
    }

    @Test
    void stBf05_13_adminHidesViolatingPostAndBlocksPeerAccessAndComments() throws Exception {
        long id = createPost(student1, "[BF05] Violating post", "Clean text initially", "question", null, false);

        mvc.perform(post("/api/v1/admin/discussions/" + id + "/hide").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("HIDDEN"));

        mvc.perform(get("/api/v1/student/discussions/" + id).with(as(student2)))
                .andExpect(status().isNotFound());

        send(post("/api/v1/student/discussions/" + id + "/comments"), student2, "{\"content\":\"Should fail\"}")
                .andExpect(status().isBadRequest());
    }

    @Test
    void stBf05_14_adminRestoresHiddenPostAndPinsToTop() throws Exception {
        long id = createPost(student1, "[BF05] Great study guide", "Step by step guide", "question", null, false);
        mvc.perform(post("/api/v1/admin/discussions/" + id + "/hide").with(as(admin))).andExpect(status().isOk());

        // Pinning hidden post -> 400
        send(patch("/api/v1/admin/discussions/" + id + "/pin"), admin, "{\"isPinned\":true}")
                .andExpect(status().isBadRequest());

        // Restore then pin
        mvc.perform(post("/api/v1/admin/discussions/" + id + "/restore").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("OPEN"));

        send(patch("/api/v1/admin/discussions/" + id + "/pin"), admin, "{\"isPinned\":true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.isPinned").value(true));
    }

    @Test
    void stBf05_15_studentReportsCommentAndAdminResolvesByHiding() throws Exception {
        long id = createPost(student1, "[BF05] Reported thread", "Normal question", "question", null, false);
        String cRes = send(post("/api/v1/student/discussions/" + id + "/comments"), student2,
                "{\"content\":\"Spam comment here\"}")
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long commentId = json.readTree(cRes).path("data").path("commentId").asLong();

        // Report comment
        send(post("/api/v1/student/discussions/" + id + "/comments/" + commentId + "/report"), student1,
                "{\"reason\":\"Spam\"}")
                .andExpect(status().isCreated());

        // Duplicate pending report -> 400
        send(post("/api/v1/student/discussions/" + id + "/comments/" + commentId + "/report"), student1,
                "{\"reason\":\"Spam again\"}")
                .andExpect(status().isBadRequest());

        // Admin lists reports and resolves with HIDE_AND_RESOLVE
        String listRes = mvc.perform(get("/api/v1/admin/discussions/reports?status=PENDING").with(as(admin)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long reportId = json.readTree(listRes).path("data").path("content").get(0).path("reportId").asLong();

        send(post("/api/v1/admin/discussions/reports/" + reportId + "/resolve"), admin,
                "{\"action\":\"HIDE_AND_RESOLVE\",\"note\":\"Confirmed spam\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RESOLVED"));

        // Comment count decremented back to 0
        mvc.perform(get("/api/v1/student/discussions/" + id).with(as(student1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.commentCount").value(0));
    }

    @Test
    void stBf05_16_adminDismissesReportAndModeratesCommentsDirectly() throws Exception {
        long id = createPost(student1, "[BF05] Comment mod thread", "Normal question", "question", null, false);
        String cRes = send(post("/api/v1/student/discussions/" + id + "/comments"), student2,
                "{\"content\":\"Borderline comment\"}")
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long commentId = json.readTree(cRes).path("data").path("commentId").asLong();

        // Report discussion then DISMISS
        send(post("/api/v1/student/discussions/" + id + "/report"), student2, "{\"reason\":\"False alarm\"}")
                .andExpect(status().isCreated());
        String listRes = mvc.perform(get("/api/v1/admin/discussions/reports?status=PENDING").with(as(admin)))
                .andReturn().getResponse().getContentAsString();
        long reportId = json.readTree(listRes).path("data").path("content").get(0).path("reportId").asLong();

        send(post("/api/v1/admin/discussions/reports/" + reportId + "/resolve"), admin,
                "{\"action\":\"DISMISS\",\"note\":\"No violation\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DISMISSED"));

        // Hide then restore comment, then delete comment
        send(patch("/api/v1/admin/discussions/comments/" + commentId + "/status"), admin,
                "{\"status\":\"HIDDEN\",\"reason\":\"Temp hide\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("HIDDEN"));

        send(patch("/api/v1/admin/discussions/comments/" + commentId + "/status"), admin,
                "{\"status\":\"VISIBLE\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("VISIBLE"));

        mvc.perform(delete("/api/v1/admin/discussions/comments/" + commentId).with(as(admin)))
                .andExpect(status().isOk());
    }

    @Test
    void stBf05_17_adminMutesAndUnmutesViolatingStudent() throws Exception {
        long id = createPost(student2, "[BF05] Open thread", "Open for comments", "question", null, false);

        send(post("/api/v1/admin/discussions/users/" + student1.getUserId() + "/mute"), admin,
                "{\"days\":3,\"reason\":\"Repeated spam\"}")
                .andExpect(status().isOk());

        // Muted student blocked from creating post and commenting -> 403
        send(post("/api/v1/student/discussions"), student1,
                "{\"title\":\"Muted try\",\"content\":\"Cannot post\",\"tag\":\"question\"}")
                .andExpect(status().isForbidden());
        send(post("/api/v1/student/discussions/" + id + "/comments"), student1,
                "{\"content\":\"Cannot comment\"}")
                .andExpect(status().isForbidden());

        // Unmute restores access
        mvc.perform(post("/api/v1/admin/discussions/users/" + student1.getUserId() + "/unmute").with(as(admin)))
                .andExpect(status().isOk());

        send(post("/api/v1/student/discussions/" + id + "/comments"), student1,
                "{\"content\":\"Back again\"}")
                .andExpect(status().isCreated());
    }

    @Test
    void stBf05_18_studentPublishesFlashcardDeckDirectlyToCommunity() throws Exception {
        // 0-card deck blocked -> 422
        String emptyRes = send(post("/api/v1/student/decks"), student1,
                "{\"title\":\"[BF05] Empty Deck\",\"mode\":\"FLASHCARD\"}")
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long emptyId = json.readTree(emptyRes).path("data").path("deckId").asLong();
        mvc.perform(post("/api/v1/student/decks/" + emptyId + "/publish").with(as(student1)))
                .andExpect(status().isUnprocessableEntity());

        // >=1 card publishes directly to PUBLIC/APPROVED
        long deckId = createDeckWithCard(student1, "[BF05] Java OOP Terms");
        mvc.perform(post("/api/v1/student/decks/" + deckId + "/publish").with(as(student1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.visibility").value("PUBLIC"))
                .andExpect(jsonPath("$.data.reviewStatus").value("APPROVED"));

        // Duplicate publish -> 409 ALREADY_PUBLIC
        mvc.perform(post("/api/v1/student/decks/" + deckId + "/publish").with(as(student1)))
                .andExpect(status().isConflict());
    }

    @Test
    void stBf05_19_peerStudiesBookmarksCopiesCommunityDeckReadOnly() throws Exception {
        long deckId = createDeckWithCard(student1, "[BF05] Shared Java Deck");
        mvc.perform(post("/api/v1/student/decks/" + deckId + "/publish").with(as(student1)))
                .andExpect(status().isOk());

        // Peer views detail
        mvc.perform(get("/api/v1/student/decks/" + deckId).with(as(student2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("[BF05] Shared Java Deck"));

        // Peer bookmarks
        mvc.perform(post("/api/v1/student/decks/" + deckId + "/bookmark").with(as(student2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.isBookmarked").value(true));

        // Peer copies to personal library
        send(post("/api/v1/student/decks/" + deckId + "/copy"), student2,
                "{\"newTitle\":\"[BF05] My Copy of Java Deck\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.newTitle").value("[BF05] My Copy of Java Deck"));

        // Peer cannot edit or delete -> 403
        send(put("/api/v1/student/decks/" + deckId), student2, "{\"title\":\"Hacked\"}")
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/student/decks/" + deckId).with(as(student2)))
                .andExpect(status().isForbidden());
    }

    @Test
    void stBf05_20_ownerUnpublishesCommunityDeckAndPeersLoseAccess() throws Exception {
        long deckId = createDeckWithCard(student1, "[BF05] Unpublish Deck");
        mvc.perform(post("/api/v1/student/decks/" + deckId + "/publish").with(as(student1))).andExpect(status().isOk());

        mvc.perform(post("/api/v1/student/decks/" + deckId + "/unpublish").with(as(student1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.visibility").value("PRIVATE"))
                .andExpect(jsonPath("$.data.reviewStatus").value("NONE"));

        mvc.perform(get("/api/v1/student/decks/" + deckId).with(as(student2)))
                .andExpect(status().isForbidden());

        // Owner can re-publish after voluntary unpublish
        mvc.perform(post("/api/v1/student/decks/" + deckId + "/publish").with(as(student1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.visibility").value("PUBLIC"));
    }

    @Test
    void stBf05_21_adminHidesViolatingCommunityDeckAndBlocksRepublish() throws Exception {
        long deckId = createDeckWithCard(student1, "[BF05] Violating Deck");
        mvc.perform(post("/api/v1/student/decks/" + deckId + "/publish").with(as(student1))).andExpect(status().isOk());

        mvc.perform(get("/api/v1/admin/community-decks?visibility=PUBLIC&search=Violating").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[*].deckId", hasItem((int) deckId)));

        send(patch("/api/v1/admin/community-decks/" + deckId + "/hide"), admin,
                "{\"reason\":\"Inappropriate content\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.isPublic").value(false));

        // Peer loses access -> 403
        mvc.perform(get("/api/v1/student/decks/" + deckId).with(as(student2)))
                .andExpect(status().isForbidden());

        // Owner cannot re-publish -> 409 MODERATION_BLOCKED
        mvc.perform(post("/api/v1/student/decks/" + deckId + "/publish").with(as(student1)))
                .andExpect(status().isConflict());
    }

    @Test
    void stBf05_22_adminPermanentlyDeletesViolatingCommunityDeck() throws Exception {
        long deckId = createDeckWithCard(student1, "[BF05] Delete Me Deck");
        mvc.perform(post("/api/v1/student/decks/" + deckId + "/publish").with(as(student1))).andExpect(status().isOk());

        // Non-admin -> 403
        mvc.perform(delete("/api/v1/admin/community-decks/" + deckId).with(as(student2)))
                .andExpect(status().isForbidden());

        // Admin deletes permanently -> 200, subsequent lookup -> 404
        mvc.perform(delete("/api/v1/admin/community-decks/" + deckId).with(as(admin)))
                .andExpect(status().isOk());

        mvc.perform(get("/api/v1/student/decks/" + deckId).with(as(student1)))
                .andExpect(status().isNotFound());
    }
}
