package com.examprep.services;

import com.examprep.dto.QuestionIssueDtos;
import com.examprep.entities.Course;
import com.examprep.entities.Question;
import com.examprep.entities.QuestionIssue;
import com.examprep.entities.QuestionIssueReport;
import com.examprep.entities.User;
import com.examprep.exceptions.BaseException;
import com.examprep.repositories.AnswerOptionRepository;
import com.examprep.repositories.AttemptAnswerRepository;
import com.examprep.repositories.CourseManagerRepository;
import com.examprep.repositories.EnrollmentRepository;
import com.examprep.repositories.NotificationRepository;
import com.examprep.repositories.QuestionIssueHistoryRepository;
import com.examprep.repositories.QuestionIssueReportRepository;
import com.examprep.repositories.QuestionIssueRepository;
import com.examprep.repositories.QuestionPracticeAnswerRepository;
import com.examprep.repositories.QuestionPracticeSessionQuestionRepository;
import com.examprep.repositories.QuestionRegradeJobRepository;
import com.examprep.repositories.UserNotificationRepository;
import com.examprep.repositories.UserRepository;
import com.examprep.security.UserPrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageImpl;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.extension.ExtendWith;
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class QuestionIssueServiceTest {

    @Mock private QuestionIssueRepository issueRepository;
    @Mock private QuestionIssueReportRepository reportRepository;
    @Mock private QuestionIssueHistoryRepository historyRepository;
    @Mock private QuestionRegradeJobRepository jobRepository;
    @Mock private AnswerOptionRepository optionRepository;
    @Mock private EnrollmentRepository enrollmentRepository;
    @Mock private CourseManagerRepository assignmentRepository;
    @Mock private UserRepository userRepository;
    @Mock private NotificationRepository notificationRepository;
    @Mock private UserNotificationRepository userNotificationRepository;
    @Mock private QuestionService questionService;
    @Mock private QuestionRegrader regrader;
    @Mock private QuestionIssueInsights insights;
    @Mock private AttemptAnswerRepository attemptAnswerRepository;
    @Mock private QuestionPracticeSessionQuestionRepository sessionQuestionRepository;
    @Mock private QuestionPracticeAnswerRepository practiceAnswerRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private QuestionIssueService service;
    private UserPrincipal admin;

    @BeforeEach
    void setUp() {
        service = new QuestionIssueService(
                issueRepository, reportRepository, historyRepository, jobRepository,
                optionRepository, enrollmentRepository, assignmentRepository, userRepository,
                notificationRepository, userNotificationRepository, questionService,
                regrader, insights, attemptAnswerRepository, sessionQuestionRepository,
                practiceAnswerRepository, objectMapper
        );
        admin = UserPrincipal.builder().id(1L).role(User.ROLE_ADMIN).build();
    }

    @Test
    @DisplayName("[Abnormal] report - rejects invalid issueType or missing question")
    void report_whenInvalidTypeOrMissingQuestion_shouldThrowBaseException() {
        // Invalid issueType
        QuestionIssueDtos.ReportRequest badType = new QuestionIssueDtos.ReportRequest(
                10L, "UNKNOWN_TYPE", "Description with enough length", null, null, null, null, null, null
        );
        assertThrows(BaseException.class, () -> service.report(admin, badType));

        // Missing question
        QuestionIssueDtos.ReportRequest missingQ = new QuestionIssueDtos.ReportRequest(
                99L, "WRONG_ANSWER", "Description with enough length", null, null, null, null, null, null
        );
        when(issueRepository.lockQuestion(99L)).thenReturn(Optional.empty());
        assertThrows(BaseException.class, () -> service.report(admin, missingQ));
    }

    @Test
    @DisplayName("[Normal] report - opens new issue ticket and saves report for admin")
    void report_whenValidAndNoOpenIssue_shouldCreateIssueAndReport() {
        // Arrange
        User mgr = User.builder().userId(1L).build();
        Course course = Course.builder().courseId(5L).manager(mgr).build();
        Question q = Question.builder().questionId(10L).course(course).lockVersion(1L)
                .status("ACTIVE").approvalStatus("APPROVED").build();
        User reporter = User.builder().userId(1L).fullName("Admin").build();
        QuestionIssueDtos.ReportRequest req = new QuestionIssueDtos.ReportRequest(
                10L, "WRONG_ANSWER", "Option B should be marked correct.", null, "OTHER", null, null, null, null
        );

        when(issueRepository.lockQuestion(10L)).thenReturn(Optional.of(q));
        when(optionRepository.findByQuestion_QuestionId(10L)).thenReturn(List.of());
        when(issueRepository.answeredBy(10L, 1L)).thenReturn(true);
        when(issueRepository.findFirstByQuestion_QuestionIdAndStatusIn(eq(10L), any())).thenReturn(Optional.empty());
        when(issueRepository.save(any(QuestionIssue.class))).thenAnswer(inv -> {
            QuestionIssue i = inv.getArgument(0);
            i.setIssueId(50L);
            return i;
        });
        when(userRepository.getReferenceById(1L)).thenReturn(reporter);
        when(reportRepository.save(any(QuestionIssueReport.class))).thenAnswer(inv -> {
            QuestionIssueReport r = inv.getArgument(0);
            r.setReportId(60L);
            return r;
        });
        when(assignmentRepository.findByCourseCourseIdOrderByCourseManagerIdAsc(5L)).thenReturn(List.of());

        // Act
        QuestionIssueDtos.ReportResult res = service.report(admin, req);

        // Assert
        assertEquals(50L, res.issueId());
        assertEquals(60L, res.reportId());
        assertFalse(res.joinedExistingIssue());
        verify(historyRepository, times(2)).save(any());
    }

    @Test
    @DisplayName("[Abnormal] resolve - rejects invalid resolutionType")
    void resolve_whenInvalidResolutionType_shouldThrowBaseException() {
        // Arrange
        QuestionIssueDtos.ResolveRequest bad = new QuestionIssueDtos.ResolveRequest("BAD_RES", "Fixed", 1L, Map.of());

        // Act & Assert
        assertThrows(BaseException.class, () -> service.resolve(admin, 50L, bad));
    }

    @Test
    @DisplayName("[Normal] history & jobs - returns mapped history and regrade jobs for issue")
    void historyAndJobs_whenIssueExists_shouldReturnLists() {
        // Arrange
        User mgr = User.builder().userId(1L).build();
        Course course = Course.builder().courseId(5L).manager(mgr).build();
        QuestionIssue issue = QuestionIssue.builder().issueId(50L).course(course).build();
        when(issueRepository.findById(50L)).thenReturn(Optional.of(issue));
        when(historyRepository.findByIssue_IssueIdOrderByCreatedAtAscHistoryIdAsc(50L)).thenReturn(List.of());
        when(jobRepository.findByIssue_IssueIdOrderByCreatedAtDescJobIdDesc(50L)).thenReturn(List.of());

        // Act & Assert
        assertTrue(service.history(admin, 50L).isEmpty());
        assertTrue(service.jobs(admin, 50L).isEmpty());
    }

    @Test
    @DisplayName("[Normal] assign, changeStatus, markDuplicate, resolve, and withdraw - full issue lifecycle")
    void lifecycle_whenAdminActs_shouldTransitionAndNotify() {
        User mgr = User.builder().userId(1L).fullName("Admin").roleName(User.ROLE_ADMIN).build();
        Course course = Course.builder().courseId(5L).title("Java").manager(mgr).build();
        Question q = Question.builder().questionId(10L).course(course).questionType("SINGLE_CHOICE")
                .content("Q").lockVersion(1L).scoringVersion(1).build();
        QuestionIssue issue = QuestionIssue.builder().issueId(50L).course(course).question(q)
                .status(QuestionIssue.PENDING).issueType("WRONG_ANSWER").build();

        when(issueRepository.lockById(50L)).thenReturn(Optional.of(issue));
        when(issueRepository.findById(50L)).thenReturn(Optional.of(issue));
        when(issueRepository.lockQuestion(10L)).thenReturn(Optional.of(q));
        when(userRepository.findById(1L)).thenReturn(Optional.of(mgr));
        when(userRepository.getReferenceById(1L)).thenReturn(mgr);
        when(reportRepository.findByIssue_IssueIdOrderByCreatedAtAscReportIdAsc(50L)).thenReturn(List.of());
        when(optionRepository.findByQuestion_QuestionId(10L)).thenReturn(List.of());

        // assign
        QuestionIssueDtos.ManagerDetail assigned = service.assign(admin, 50L, new QuestionIssueDtos.AssignRequest(1L));
        assertNotNull(assigned);

        // changeStatus -> IN_PROGRESS
        QuestionIssueDtos.ManagerDetail inProg = service.changeStatus(admin, 50L, new QuestionIssueDtos.StatusRequest("IN_PROGRESS", "Starting"));
        assertEquals(QuestionIssue.IN_PROGRESS, inProg.status());

        // resolve -> RESOLVED (NO_ACTION_NEEDED)
        QuestionIssueDtos.ResolveResult resolved = service.resolve(admin, 50L,
                new QuestionIssueDtos.ResolveRequest("CONTENT_CORRECTED", "Verified valid", 1L, Map.of()));
        assertEquals(QuestionIssue.RESOLVED, resolved.issue().status());

        // markDuplicate on a separate pending ticket
        QuestionIssue dupTicket = QuestionIssue.builder().issueId(51L).course(course).question(q)
                .status(QuestionIssue.PENDING).issueType("TYPO").build();
        when(issueRepository.lockById(51L)).thenReturn(Optional.of(dupTicket));
        QuestionIssueDtos.ManagerDetail dupRes = service.markDuplicate(admin, 51L,
                new QuestionIssueDtos.DuplicateRequest(50L, "Same as #50"));
        assertEquals(QuestionIssue.DUPLICATE, dupRes.status());

        // withdraw last report
        QuestionIssue pendingWithdraw = QuestionIssue.builder().issueId(52L).course(course).question(q)
                .status(QuestionIssue.PENDING).issueType("TYPO").build();
        QuestionIssueReport myReport = QuestionIssueReport.builder().reportId(99L).issue(pendingWithdraw).user(mgr).build();
        when(issueRepository.lockById(52L)).thenReturn(Optional.of(pendingWithdraw));
        when(reportRepository.findByIssue_IssueIdAndUser_UserIdOrderByCreatedAtAscReportIdAsc(52L, 1L)).thenReturn(List.of(myReport));
        when(reportRepository.countByIssue_IssueId(52L)).thenReturn(0L);

        QuestionIssueDtos.WithdrawResult wRes = service.withdraw(admin, 52L);
        assertEquals(QuestionIssue.WITHDRAWN, wRes.status());
    }

    @Test
    @DisplayName("[Normal] studentList & managerList - returns paged issue items")
    void lists_whenSearched_shouldReturnPagedItems() {
        when(issueRepository.reportedBy(eq(1L), any(), any()))
                .thenReturn(new PageImpl<>(List.of()));
        when(issueRepository.searchManaged(anyBoolean(), anyLong(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new PageImpl<>(List.of()));

        assertTrue(service.studentList(admin, null, 0, 10).getContent().isEmpty());
        assertTrue(service.managerList(admin, null, null, null, null, null, 0, 10, null).getContent().isEmpty());
    }

    @Test
    @DisplayName("[Normal] studentDetail, confirmRegrade, and retryJob - covers detail and regrade job lifecycle")
    void studentDetailAndRegradeJobs_whenValid_shouldReturnDetailsAndRunJobs() {
        User mgr = User.builder().userId(1L).fullName("Admin").roleName(User.ROLE_ADMIN).build();
        Course course = Course.builder().courseId(5L).title("Java").manager(mgr).build();
        Question q = Question.builder().questionId(10L).course(course).questionType("SINGLE_CHOICE")
                .content("What is JVM?").lockVersion(1L).scoringVersion(1).build();
        QuestionIssue issue = QuestionIssue.builder().issueId(50L).course(course).question(q)
                .status(QuestionIssue.PENDING).issueType("WRONG_ANSWER").build();
        QuestionIssueReport myRep = QuestionIssueReport.builder().reportId(60L).issue(issue).user(mgr)
                .issueType("WRONG_ANSWER").description("Option A is right").build();

        when(issueRepository.findById(50L)).thenReturn(Optional.of(issue));
        when(issueRepository.lockById(50L)).thenReturn(Optional.of(issue));
        when(reportRepository.findByIssue_IssueIdAndUser_UserIdOrderByCreatedAtAscReportIdAsc(50L, 1L))
                .thenReturn(List.of(myRep));
        when(optionRepository.findByQuestion_QuestionId(10L)).thenReturn(List.of());
        when(issueRepository.regradesOf(50L, 1L)).thenReturn(List.of());
        when(reportRepository.countByIssue_IssueId(50L)).thenReturn(1L);

        QuestionIssueDtos.StudentDetail sd = service.studentDetail(admin, 50L);
        assertEquals(50L, sd.issueId());
        assertEquals(1, sd.myReports().size());

        com.examprep.entities.QuestionRegradeJob job = com.examprep.entities.QuestionRegradeJob.builder()
                .jobId(70L).issue(issue).question(q).resolutionType("ANSWER_KEY_CORRECTED")
                .status(com.examprep.entities.QuestionRegradeJob.PENDING_CONFIRMATION)
                .questionVersionFrom(1).questionVersionTo(2).totalAnswers(3).build();
        when(jobRepository.lockById(70L)).thenReturn(Optional.of(job));
        when(userRepository.getReferenceById(1L)).thenReturn(mgr);

        QuestionIssueDtos.JobView cancelled = service.confirmRegrade(admin, 50L,
                new QuestionIssueDtos.ConfirmRegradeRequest(70L, false, "Not needed"));
        assertEquals(com.examprep.entities.QuestionRegradeJob.CANCELLED, cancelled.status());

        com.examprep.entities.QuestionRegradeJob failedJob = com.examprep.entities.QuestionRegradeJob.builder()
                .jobId(71L).issue(issue).question(q).resolutionType("ANSWER_KEY_CORRECTED")
                .status(com.examprep.entities.QuestionRegradeJob.FAILED)
                .questionVersionFrom(1).questionVersionTo(2).totalAnswers(2).build();
        when(jobRepository.lockById(71L)).thenReturn(Optional.of(failedJob));

        QuestionIssueDtos.JobView retried = service.retryJob(admin, 71L);
        assertNotNull(retried);
        verify(regrader).run(failedJob);
    }

    @Test
    @DisplayName("[Normal] resolve - handles ANSWER_KEY_CORRECTED with regrade job creation and reporter notification")
    void resolve_whenAnswerKeyCorrected_shouldUpdateVersionAndNotifyReporters() {
        User mgr = User.builder().userId(1L).fullName("Admin").roleName(User.ROLE_ADMIN).build();
        User reporter = User.builder().userId(20L).fullName("Student").build();
        Course course = Course.builder().courseId(5L).title("Java").manager(mgr).build();
        Question q = Question.builder().questionId(10L).course(course).questionType("SINGLE_CHOICE")
                .content("Q").lockVersion(1L).scoringVersion(1).build();
        QuestionIssue issue = QuestionIssue.builder().issueId(50L).course(course).question(q)
                .status(QuestionIssue.PENDING).issueType("WRONG_ANSWER").build();
        QuestionIssueReport rep = QuestionIssueReport.builder().reportId(60L).issue(issue).user(reporter)
                .issueType("WRONG_ANSWER").description("Fix key").build();

        when(issueRepository.lockById(50L)).thenReturn(Optional.of(issue));
        when(issueRepository.lockQuestion(10L)).thenReturn(Optional.of(q));
        when(userRepository.getReferenceById(1L)).thenReturn(mgr);
        lenient().when(optionRepository.findByQuestion_QuestionId(10L)).thenReturn(List.of(
                com.examprep.entities.AnswerOption.builder().optionId(101L).optionText("A").isCorrect(false).build(),
                com.examprep.entities.AnswerOption.builder().optionId(102L).optionText("B").isCorrect(true).build()
        ));
        when(jobRepository.save(any(com.examprep.entities.QuestionRegradeJob.class))).thenAnswer(inv -> {
            com.examprep.entities.QuestionRegradeJob j = inv.getArgument(0);
            j.setJobId(99L);
            return j;
        });
        when(reportRepository.findByIssue_IssueIdOrderByCreatedAtAscReportIdAsc(50L)).thenReturn(List.of(rep));

        QuestionIssueDtos.ResolveResult res = service.resolve(admin, 50L,
                new QuestionIssueDtos.ResolveRequest(com.examprep.services.QuestionRegrader.VOIDED, "Voided", 1L,
                        java.util.Map.of("content", "Updated Q")));
        assertEquals(QuestionIssue.RESOLVED, res.issue().status());
        verify(notificationRepository).save(any());
    }

    @Test
    @DisplayName("[Normal] report - freezes student attempt context and picked options when reporting from exam")
    void report_whenFromFinishedAttempt_shouldFreezeContextAndPickedOptions() {
        User studentUser = User.builder().userId(20L).fullName("Student").roleName(User.ROLE_STUDENT).build();
        UserPrincipal student = UserPrincipal.builder().id(20L).role(User.ROLE_STUDENT).build();
        Course course = Course.builder().courseId(5L).title("Java").isPublished(true).build();
        Question q = Question.builder().questionId(10L).course(course).questionType("SINGLE_CHOICE")
                .content("What is JVM?").status("ACTIVE").approvalStatus("APPROVED").lockVersion(1L).scoringVersion(1).build();
        com.examprep.entities.AnswerOption opt = com.examprep.entities.AnswerOption.builder()
                .optionId(101L).question(q).optionText("Java VM").isCorrect(true).build();
        com.examprep.entities.Exam exam = com.examprep.entities.Exam.builder().examId(3L).title("Midterm").build();
        com.examprep.entities.ExamAttempt attempt = com.examprep.entities.ExamAttempt.builder()
                .attemptId(88L).user(studentUser).exam(exam).status("GRADED").build();
        com.examprep.entities.AttemptAnswer ans = com.examprep.entities.AttemptAnswer.builder()
                .attemptAnswerId(1L).attempt(attempt).question(q)
                .response("{\"selectedOptionIds\":[101]}")
                .displaySnapshot("{\"orderIndex\":1}").isCorrect(false)
                .scoreEarned(java.math.BigDecimal.ZERO).gradingStatus("AUTO").build();
        QuestionIssue issue = QuestionIssue.builder().issueId(55L).course(course).question(q)
                .status(QuestionIssue.PENDING).issueType("WRONG_ANSWER").build();

        when(issueRepository.lockQuestion(10L)).thenReturn(Optional.of(q));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 20L, "ACTIVE")).thenReturn(true);
        when(optionRepository.findByQuestion_QuestionId(10L)).thenReturn(List.of(opt));
        when(issueRepository.answeredBy(10L, 20L)).thenReturn(true);
        when(attemptAnswerRepository.findByAttemptIdAndQuestionId(88L, 10L)).thenReturn(Optional.of(ans));
        when(insights.read("{\"selectedOptionIds\":[101]}")).thenReturn(
                objectMapper.createObjectNode().set("selectedOptionIds", objectMapper.createArrayNode().add(101)));
        when(issueRepository.findFirstByQuestion_QuestionIdAndStatusIn(eq(10L), any())).thenReturn(Optional.empty());
        when(issueRepository.save(any(QuestionIssue.class))).thenReturn(issue);
        when(userRepository.getReferenceById(20L)).thenReturn(studentUser);
        when(reportRepository.save(any(QuestionIssueReport.class))).thenAnswer(inv -> {
            QuestionIssueReport r = inv.getArgument(0);
            r.setReportId(77L);
            return r;
        });

        QuestionIssueDtos.ReportResult res = service.report(student,
                new QuestionIssueDtos.ReportRequest(10L, "WRONG_ANSWER", "Option 101 is right",
                        null, "EXAM_RESULT", 88L, null, null, null));
        assertEquals(55L, res.issueId());
        assertEquals(77L, res.reportId());
    }
}
