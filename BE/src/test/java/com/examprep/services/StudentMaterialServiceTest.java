package com.examprep.services;

import com.examprep.dto.PageResponse;
import com.examprep.dto.student.MaterialResponses;
import com.examprep.entities.Course;
import com.examprep.entities.Document;
import com.examprep.entities.User;
import com.examprep.exceptions.BadRequestException;
import com.examprep.exceptions.BaseException;
import com.examprep.exceptions.ForbiddenException;
import com.examprep.exceptions.ResourceNotFoundException;
import com.examprep.repositories.AiUsageLogRepository;
import com.examprep.repositories.CourseRepository;
import com.examprep.repositories.DocumentRepository;
import com.examprep.repositories.EnrollmentRepository;
import com.examprep.repositories.ExamAttemptRepository;
import com.examprep.repositories.ModuleRepository;
import com.examprep.repositories.QuestionRepository;
import com.examprep.repositories.QuizGenerationJobRepository;
import com.examprep.repositories.UserRepository;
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
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StudentMaterialServiceTest {

    @Mock private DocumentRepository documentRepository;
    @Mock private EnrollmentRepository enrollmentRepository;
    @Mock private CourseRepository courseRepository;
    @Mock private UserRepository userRepository;
    @Mock private QuizGenerationJobRepository jobRepository;
    @Mock private ExamAttemptRepository attemptRepository;
    @Mock private AiUsageLogRepository logRepository;
    @Mock private QuestionRepository questionRepository;
    @Mock private StudentAttemptService attemptService;
    @Mock private MaterialTextReader reader;
    @Mock private MaterialStorage storage;
    @Mock private AiQuotaService quota;
    @Mock private QuizGenerationWorker worker;
    @Mock private PlatformTransactionManager transactionManager;
    @Mock private ModuleRepository moduleRepository;

    private StudentMaterialServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new StudentMaterialServiceImpl(
                documentRepository, enrollmentRepository, courseRepository,
                userRepository, jobRepository, attemptRepository, logRepository,
                questionRepository, attemptService, reader, storage, quota,
                worker, transactionManager, moduleRepository
        );
    }

    @Test
    @DisplayName("[Normal] upload - stores new PDF material and persists Document")
    void upload_whenNewValidPdf_shouldExtractStoreAndPersist() {
        // Arrange
        byte[] content = "PDF content bytes".getBytes();
        Course course = Course.builder().courseId(5L).isPublished(true).build();
        User student = User.builder().userId(100L).build();

        when(courseRepository.findById(5L)).thenReturn(Optional.of(course));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(true);
        when(documentRepository.findByUserUserIdAndSha256(eq(100L), anyString())).thenReturn(Optional.empty());
        when(documentRepository.countByUserUserId(100L)).thenReturn(0L);
        when(documentRepository.sumFileSizeKbByUserId(100L)).thenReturn(0L);
        when(reader.read("notes.pdf", content)).thenReturn("Extracted notes");
        when(reader.pageCount("notes.pdf", content)).thenReturn(3);
        when(storage.newPublicId(100L, "notes.pdf")).thenReturn("pub-1");
        when(storage.store("pub-1", "notes.pdf", content)).thenReturn("https://cdn/notes.pdf");
        when(userRepository.findById(100L)).thenReturn(Optional.of(student));
        when(documentRepository.save(any(Document.class))).thenAnswer(inv -> {
            Document d = inv.getArgument(0);
            d.setDocId(77L);
            return d;
        });

        // Act
        MaterialResponses.Uploaded uploaded = service.upload(100L, "notes.pdf", content, 5L, "Lecture 1");

        // Assert
        assertEquals(77L, uploaded.documentId());
        assertFalse(uploaded.duplicate());
        assertEquals("Lecture 1", uploaded.title());
    }

    @Test
    @DisplayName("[Abnormal] upload - rejects unsupported file extension, blank filename, or unenrolled course")
    void upload_whenInvalidFileOrNotEnrolled_shouldThrow() {
        // Blank file name
        assertThrows(BadRequestException.class, () -> service.upload(100L, " ", new byte[]{1}, null, null));
        // Unsupported extension
        assertThrows(BaseException.class, () -> service.upload(100L, "image.png", new byte[]{1}, null, null));
        // Empty bytes
        assertThrows(BadRequestException.class, () -> service.upload(100L, "doc.pdf", new byte[0], null, null));

        // Unenrolled course
        Course course = Course.builder().courseId(5L).isPublished(true).build();
        when(courseRepository.findById(5L)).thenReturn(Optional.of(course));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(false);
        assertThrows(ForbiddenException.class, () -> service.upload(100L, "doc.pdf", new byte[]{1, 2}, 5L, null));
    }

    @Test
    @DisplayName("[Normal] storageQuota & list - returns current usage and paged materials")
    void storageQuotaAndList_whenCalled_shouldReturnQuotaAndItems() {
        // Arrange
        when(documentRepository.sumFileSizeKbByUserId(100L)).thenReturn(512L);
        when(documentRepository.countByUserUserId(100L)).thenReturn(4L);

        MaterialResponses.DocumentSummary summary = new MaterialResponses.DocumentSummary(
                11L, "Notes", "notes.pdf", 5, Instant.now());
        when(documentRepository.findSummaries(eq(100L), isNull(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(summary)));
        when(documentRepository.findCourseLinks(100L, List.of(11L))).thenReturn(List.of());
        when(jobRepository.findByUserUserIdAndDocumentDocIdInOrderByCreatedAtDesc(100L, List.of(11L)))
                .thenReturn(List.of());

        // Act
        MaterialResponses.StorageQuota quotaRes = service.storageQuota(100L);
        PageResponse<MaterialResponses.DocumentItem> page = service.list(100L, null, 0, 10);

        // Assert
        assertEquals(512L, quotaRes.usedKb());
        assertEquals(4L, quotaRes.usedFiles());
        assertEquals(1, page.getContent().size());
        assertEquals("Notes", page.getContent().get(0).title());
    }

    @Test
    @DisplayName("[Abnormal] lookup - throws BadRequestException for invalid SHA-256 and ResourceNotFoundException when absent")
    void lookup_whenInvalidOrMissing_shouldThrow() {
        // Invalid sha
        assertThrows(BadRequestException.class, () -> service.lookup(100L, "not-a-sha"));

        // Valid sha but missing
        String validSha = "a".repeat(64);
        when(documentRepository.findByUserUserIdAndSha256(100L, validSha)).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class, () -> service.lookup(100L, validSha));
    }

    @Test
    @DisplayName("[Normal] lookup - returns matching material with linked courses")
    void lookup_whenExists_shouldReturnLookupView() {
        // Arrange
        String validSha = "b".repeat(64);
        Course c = Course.builder().courseId(3L).title("Algorithms").build();
        Document doc = Document.builder()
                .docId(15L).title("Algo PDF").fileName("algo.pdf")
                .courses(new LinkedHashSet<>(Set.of(c))).build();
        when(documentRepository.findByUserUserIdAndSha256(100L, validSha)).thenReturn(Optional.of(doc));

        // Act
        MaterialResponses.Lookup res = service.lookup(100L, validSha);

        // Assert
        assertEquals(15L, res.documentId());
        assertEquals(1, res.courses().size());
    }

    @Test
    @DisplayName("[Normal] attachCourse, delete, generateQuiz, job, and history - material lifecycle")
    void lifecycle_whenValid_shouldAttachGenerateAndDelete() {
        User student = User.builder().userId(100L).build();
        Course course = Course.builder().courseId(5L).title("Java").isPublished(true).build();
        Document doc = Document.builder().docId(15L).user(student).title("Notes").fileName("notes.pdf")
                .storageKey("pub-1").extractedContent("Java OOP concepts and inheritance.")
                .courses(new LinkedHashSet<>()).build();

        when(documentRepository.findOwned(15L, 100L)).thenReturn(Optional.of(doc));
        when(courseRepository.findById(5L)).thenReturn(Optional.of(course));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(true);

        MaterialResponses.Lookup attached = service.attachCourse(100L, 15L, 5L);
        assertEquals(1, attached.courses().size());

        when(jobRepository.existsByUserUserIdAndDocumentDocIdAndStatusIn(eq(100L), eq(15L), anyList())).thenReturn(false);
        when(quota.snapshot(100L)).thenReturn(new AiQuotaService.Snapshot(
                10000, 0, 0, Instant.now().plusSeconds(3600), null, 0, null, null, 0, 0));
        when(quota.allocate(any(), anyList())).thenReturn(List.of("FREE"));
        when(userRepository.getReferenceById(100L)).thenReturn(student);
        when(userRepository.findById(100L)).thenReturn(Optional.of(student));
        when(userRepository.findById(100L)).thenReturn(Optional.of(student));
        when(logRepository.save(any())).thenAnswer(inv -> {
            com.examprep.entities.AiUsageLog l = inv.getArgument(0);
            l.setLogId(88L);
            return l;
        });
        when(jobRepository.saveAndFlush(any())).thenAnswer(inv -> {
            com.examprep.entities.QuizGenerationJob j = inv.getArgument(0);
            j.setJobId(99L);
            return j;
        });

        MaterialResponses.JobAccepted accepted = service.generateQuiz(100L, 15L,
                new com.examprep.dto.student.MaterialRequests.GenerateQuiz(5, "EASY", null, null, "Java Quiz", null, 15));
        assertEquals(99L, accepted.jobId());

        com.examprep.entities.QuizGenerationJob job = com.examprep.entities.QuizGenerationJob.builder()
                .jobId(99L).user(student).document(doc).status("COMPLETED").progress(100).questionCount(5).build();
        when(jobRepository.findByJobIdAndUserUserId(99L, 100L)).thenReturn(Optional.of(job));
        assertEquals("COMPLETED", service.job(100L, 99L).status());

        when(jobRepository.findHistorySummaries(eq(100L), any(Pageable.class))).thenReturn(new PageImpl<>(List.of()));
        assertTrue(service.history(100L, 0, 10).getContent().isEmpty());

        service.delete(100L, 15L);
        verify(storage).delete("pub-1");
        verify(documentRepository).delete(doc);
    }

    @Test
    @DisplayName("[Normal] start - starts quiz attempt from completed job and sets takeAs")
    void start_whenCompletedJobExists_shouldStartAndSetTakeAs() {
        User student = User.builder().userId(100L).build();
        com.examprep.entities.Exam resultExam = com.examprep.entities.Exam.builder().examId(77L).build();
        com.examprep.entities.QuizGenerationJob job = com.examprep.entities.QuizGenerationJob.builder()
                .jobId(99L).user(student).status("COMPLETED").resultExam(resultExam).build();
        com.examprep.dto.attempt.AttemptResponses.Session sess = new com.examprep.dto.attempt.AttemptResponses.Session(
                500L, 77L, "Quiz", "IN_PROGRESS", Instant.now(), null, Instant.now(),
                java.math.BigDecimal.TEN, List.of(), List.of(), "MATERIAL_QUIZ", 99L, "PRACTICE");
        com.examprep.entities.ExamAttempt attempt = com.examprep.entities.ExamAttempt.builder()
                .attemptId(500L).mode("EXAM").build();

        when(jobRepository.findByJobIdAndUserUserId(99L, 100L)).thenReturn(Optional.of(job));
        when(attemptService.start(100L, 77L, null)).thenReturn(sess);
        when(attemptRepository.findById(500L)).thenReturn(Optional.of(attempt));

        MaterialResponses.Started started = service.start(100L, 99L,
                new com.examprep.dto.student.MaterialRequests.StartQuiz("PRACTICE"));
        assertEquals(500L, started.attemptId());
        assertEquals("PRACTICE", started.takeAs());
    }

    @Test
    @DisplayName("[Normal] upload - extracts PDF text, stores file, and rejects when storage quota exceeded")
    void upload_whenValidPdfOrQuotaExceeded_shouldSucceedOrThrow() {
        User student = User.builder().userId(100L).build();
        Course course = Course.builder().courseId(5L).title("Java").isPublished(true).build();
        byte[] bytes = "PDF content".getBytes();

        when(courseRepository.findById(5L)).thenReturn(Optional.of(course));
        when(enrollmentRepository.existsByCourse_CourseIdAndUser_UserIdAndStatus(5L, 100L, "ACTIVE")).thenReturn(true);
        when(documentRepository.findByUserUserIdAndSha256(eq(100L), anyString())).thenReturn(Optional.empty());
        when(documentRepository.countByUserUserId(100L)).thenReturn(1L);
        when(documentRepository.sumFileSizeKbByUserId(100L)).thenReturn(100L);
        when(reader.read("notes.pdf", bytes)).thenReturn("Java OOP notes");
        when(reader.pageCount("notes.pdf", bytes)).thenReturn(2);
        when(storage.newPublicId(100L, "notes.pdf")).thenReturn("pub-notes");
        when(storage.store("pub-notes", "notes.pdf", bytes)).thenReturn("https://cdn/notes.pdf");
        when(userRepository.getReferenceById(100L)).thenReturn(student);
        when(userRepository.findById(100L)).thenReturn(Optional.of(student));
        when(documentRepository.save(any())).thenAnswer(inv -> {
            Document d = inv.getArgument(0);
            d.setDocId(55L);
            return d;
        });

        MaterialResponses.Uploaded up = service.upload(100L, "notes.pdf", bytes, 5L, "Notes");
        assertEquals(55L, up.documentId());
        assertEquals(2, up.pageCount());

        when(documentRepository.sumFileSizeKbByUserId(100L)).thenReturn(500_000L);
        assertThrows(com.examprep.exceptions.BaseException.class,
                () -> service.upload(100L, "notes.pdf", bytes, 5L, "Notes"));
    }
}
