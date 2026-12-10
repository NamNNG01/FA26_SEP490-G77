package com.examprep.services.student;

import com.examprep.dto.FlashcardImportDtos;
import com.examprep.entities.CardImport;
import com.examprep.entities.Deck;
import com.examprep.entities.User;
import com.examprep.exceptions.BadRequestException;
import com.examprep.exceptions.ResourceNotFoundException;
import com.examprep.repositories.AiUsageLogRepository;
import com.examprep.repositories.CardImportRepository;
import com.examprep.repositories.CourseManagerRepository;
import com.examprep.repositories.CourseRepository;
import com.examprep.repositories.DeckRepository;
import com.examprep.repositories.EnrollmentRepository;
import com.examprep.repositories.FlashcardRepository;
import com.examprep.repositories.ModuleRepository;
import com.examprep.repositories.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CardImportServiceTest {

    @Mock private StudentDeckService deckService;
    @Mock private DeckRepository deckRepository;
    @Mock private FlashcardRepository cardRepository;
    @Mock private CardImportRepository importRepository;
    @Mock private PlatformTransactionManager transactionManager;
    @Mock private CourseRepository courseRepository;
    @Mock private CourseManagerRepository courseManagerRepository;
    @Mock private AiUsageLogRepository aiUsageLogRepository;
    @Mock private ModuleRepository moduleRepository;
    @Mock private UserRepository userRepository;
    @Mock private EnrollmentRepository enrollmentRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private CardImportService service;

    @BeforeEach
    void setUp() {
        service = new CardImportService(
                deckService, deckRepository, cardRepository, importRepository,
                objectMapper, transactionManager, courseRepository, courseManagerRepository,
                aiUsageLogRepository, moduleRepository, userRepository, enrollmentRepository
        );
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
    }

    @Test
    @DisplayName("[Normal] preview - parses XLSX rows and counts valid vs invalid cards")
    void preview_whenValidXlsx_shouldReturnPreviewCounts() throws Exception {
        // Arrange
        byte[] xlsxBytes;
        try (org.apache.poi.xssf.usermodel.XSSFWorkbook wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook();
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            org.apache.poi.ss.usermodel.Sheet sheet = wb.createSheet("Cards");
            org.apache.poi.ss.usermodel.Row h = sheet.createRow(0);
            h.createCell(0).setCellValue("#");
            h.createCell(1).setCellValue("front");
            h.createCell(2).setCellValue("back");
            org.apache.poi.ss.usermodel.Row r1 = sheet.createRow(1);
            r1.createCell(0).setCellValue("1");
            r1.createCell(1).setCellValue("What is JVM?");
            r1.createCell(2).setCellValue("Java Virtual Machine");
            org.apache.poi.ss.usermodel.Row r2 = sheet.createRow(2);
            r2.createCell(0).setCellValue("2");
            r2.createCell(1).setCellValue("x".repeat(2005));
            r2.createCell(2).setCellValue("Too long front");
            wb.write(out);
            xlsxBytes = out.toByteArray();
        }
        MockMultipartFile file = new MockMultipartFile("file", "cards.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", xlsxBytes);
        User owner = User.builder().userId(100L).build();
        Deck deck = Deck.builder().deckId(1L).user(owner).mode("FLASHCARD").build();
        when(deckRepository.findById(1L)).thenReturn(Optional.of(deck));
        when(cardRepository.findByDeckDeckIdOrderByCardIdAsc(1L)).thenReturn(java.util.List.of());

        // Act
        FlashcardImportDtos.PreviewResponse res = service.preview(100L, file, 1L);

        // Assert
        assertEquals("cards.xlsx", res.fileName());
        assertEquals(1, res.validCount());
        assertEquals(1, res.invalidCount());
    }

    @Test
    @DisplayName("[Abnormal] start - rejects empty file or unsupported extension")
    void start_whenEmptyOrUnsupportedFile_shouldThrowBadRequest() {
        // Arrange
        User owner = User.builder().userId(100L).build();
        Deck deck = Deck.builder().deckId(1L).user(owner).mode("FLASHCARD").build();
        when(deckService.editableDeck(100L, 1L)).thenReturn(deck);

        MockMultipartFile empty = new MockMultipartFile("file", "cards.csv", "text/csv", new byte[0]);
        MockMultipartFile txt = new MockMultipartFile("file", "cards.txt", "text/plain", "a,b".getBytes(StandardCharsets.UTF_8));

        // Act & Assert
        assertThrows(BadRequestException.class, () -> service.start(100L, 1L, empty));
        assertThrows(BadRequestException.class, () -> service.start(100L, 1L, txt));
    }

    @Test
    @DisplayName("[Normal] status - returns import status and throws ResourceNotFoundException when missing")
    void status_whenFoundOrMissing_shouldReturnStatusOrThrow() {
        // Arrange
        User owner = User.builder().userId(100L).build();
        Deck deck = Deck.builder().deckId(1L).user(owner).build();
        when(deckRepository.findById(1L)).thenReturn(Optional.of(deck));

        // Missing
        when(importRepository.findById(9L)).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class, () -> service.status(100L, 1L, 9L));

        // Found
        CardImport imp = CardImport.builder()
                .importId(9L).deckId(1L).status("COMPLETED").totalRows(10).progress(100)
                .successCount(9).errorRowsJson("[{\"row\":2,\"reason\":\"blank\"}]").build();
        when(importRepository.findById(9L)).thenReturn(Optional.of(imp));

        CardImportService.Status st = service.status(100L, 1L, 9L);
        assertEquals("COMPLETED", st.status());
        assertEquals(9, st.successCount());
        assertEquals(1, st.errorRows().size());
    }

    @Test
    @DisplayName("[Normal] bulk - creates new deck and saves valid flashcards")
    void bulk_whenTargetNewDeck_shouldCreateDeckAndSaveCards() {
        User owner = User.builder().userId(100L).build();
        Deck createdDeck = Deck.builder().deckId(10L).user(owner).title("Java Deck").mode("FLASHCARD").build();
        when(userRepository.getReferenceById(100L)).thenReturn(owner);
        when(userRepository.findById(100L)).thenReturn(Optional.of(owner));
        when(deckRepository.save(any(Deck.class))).thenReturn(createdDeck);
        when(cardRepository.findByDeckDeckIdOrderByCardIdAsc(10L)).thenReturn(List.of());
        when(cardRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));

        FlashcardImportDtos.BulkSaveRequest req = new FlashcardImportDtos.BulkSaveRequest(
                null,
                new FlashcardImportDtos.NewDeckRequest("Java Deck", "Core concepts", false, null, null),
                "IMPORT",
                null,
                true,
                List.of(
                        new FlashcardImportDtos.CardInput("JVM", "Java Virtual Machine"),
                        new FlashcardImportDtos.CardInput("JDK", "Java Development Kit")
                )
        );

        FlashcardImportDtos.BulkSaveResponse res = service.bulk(100L, req);
        assertEquals(10L, res.deckId());
        assertEquals(2, res.createdCount());
        assertEquals(0, res.skippedDuplicateCount());
    }

    @Test
    @DisplayName("[Normal] preview - parses DOCX table with duplicates and counts rows")
    void preview_whenDocxWithDuplicates_shouldCountDuplicates() throws Exception {
        User owner = User.builder().userId(100L).build();
        Deck deck = Deck.builder().deckId(1L).user(owner).mode("FLASHCARD").build();
        when(deckRepository.findById(1L)).thenReturn(Optional.of(deck));
        when(cardRepository.findByDeckDeckIdOrderByCardIdAsc(1L)).thenReturn(List.of(
                com.examprep.entities.Flashcard.builder().cardId(1L).frontText("JVM").backText("Java Virtual Machine").build()
        ));

        byte[] docxBytes;
        try (org.apache.poi.xwpf.usermodel.XWPFDocument doc = new org.apache.poi.xwpf.usermodel.XWPFDocument();
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            org.apache.poi.xwpf.usermodel.XWPFTable table = doc.createTable(3, 3);
            table.getRow(0).getCell(0).setText("#");
            table.getRow(0).getCell(1).setText("Front");
            table.getRow(0).getCell(2).setText("Back");
            table.getRow(1).getCell(0).setText("1");
            table.getRow(1).getCell(1).setText("JVM");
            table.getRow(1).getCell(2).setText("Java Virtual Machine");
            table.getRow(2).getCell(0).setText("2");
            table.getRow(2).getCell(1).setText("JRE");
            table.getRow(2).getCell(2).setText("Java Runtime");
            doc.write(out);
            docxBytes = out.toByteArray();
        }
        MockMultipartFile file = new MockMultipartFile("file", "cards.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", docxBytes);

        FlashcardImportDtos.PreviewResponse res = service.preview(100L, file, 1L);
        assertEquals(2, res.totalRows());
        assertEquals(1, res.validCount());
        assertEquals(1, res.duplicateCount());
    }

    @Test
    @DisplayName("[Normal] preview & process - parses PDF preview and marks lost import job FAILED")
    void previewPdfAndProcessLostJob_shouldParsePdfAndFailLostJob() throws Exception {
        User owner = User.builder().userId(100L).build();
        Deck deck = Deck.builder().deckId(1L).user(owner).mode("FLASHCARD").build();
        when(deckRepository.findById(1L)).thenReturn(Optional.of(deck));
        when(cardRepository.findByDeckDeckIdOrderByCardIdAsc(1L)).thenReturn(List.of());

        byte[] pdfBytes;
        try (org.apache.pdfbox.pdmodel.PDDocument doc = new org.apache.pdfbox.pdmodel.PDDocument();
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            org.apache.pdfbox.pdmodel.PDPage page = new org.apache.pdfbox.pdmodel.PDPage();
            doc.addPage(page);
            try (org.apache.pdfbox.pdmodel.PDPageContentStream cs = new org.apache.pdfbox.pdmodel.PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), 12);
                cs.newLineAtOffset(50, 700);
                cs.showText("1 | What is OOP? | Object-Oriented Programming");
                cs.endText();
            }
            doc.save(out);
            pdfBytes = out.toByteArray();
        }
        MockMultipartFile pdf = new MockMultipartFile("file", "cards.pdf", "application/pdf", pdfBytes);
        FlashcardImportDtos.PreviewResponse res = service.preview(100L, pdf, 1L);
        assertEquals("PDF", res.fileType());

        CardImport job = CardImport.builder().importId(55L).deckId(1L).status("PROCESSING").build();
        when(importRepository.findById(55L)).thenReturn(Optional.of(job));
        service.process(55L);
        assertEquals("FAILED", job.getStatus());
    }

    @Test
    @DisplayName("[Normal] preview - parses XLSX workbook cells and detects valid rows")
    void preview_whenXlsxWorkbook_shouldParseCellsAndCountValidRows() throws Exception {
        User owner = User.builder().userId(100L).build();
        Deck deck = Deck.builder().deckId(1L).user(owner).mode("FLASHCARD").build();
        when(deckRepository.findById(1L)).thenReturn(Optional.of(deck));
        when(cardRepository.findByDeckDeckIdOrderByCardIdAsc(1L)).thenReturn(List.of());

        byte[] xlsxBytes;
        try (org.apache.poi.xssf.usermodel.XSSFWorkbook wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook();
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            org.apache.poi.ss.usermodel.Sheet sheet = wb.createSheet("Cards");
            org.apache.poi.ss.usermodel.Row h = sheet.createRow(0);
            h.createCell(0).setCellValue("#");
            h.createCell(1).setCellValue("Front");
            h.createCell(2).setCellValue("Back");
            org.apache.poi.ss.usermodel.Row r1 = sheet.createRow(1);
            r1.createCell(0).setCellValue("1");
            r1.createCell(1).setCellValue("Polymorphism");
            r1.createCell(2).setCellValue("Many forms");
            org.apache.poi.ss.usermodel.Row r2 = sheet.createRow(2);
            r2.createCell(0).setCellValue("2");
            r2.createCell(1).setCellValue(42);
            r2.createCell(2).setCellValue(true);
            wb.write(out);
            xlsxBytes = out.toByteArray();
        }
        MockMultipartFile xlsx = new MockMultipartFile("file", "cards.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", xlsxBytes);

        FlashcardImportDtos.PreviewResponse res = service.preview(100L, xlsx, 1L);
        assertEquals("XLSX", res.fileType());
        assertEquals(2, res.totalRows());
        assertEquals(2, res.validCount());
    }

    @Test
    @DisplayName("[Normal] start & process - parses CSV file and inserts flashcard chunk")
    void startAndProcess_whenValidCsv_shouldInsertCardsAndComplete() {
        User owner = User.builder().userId(100L).build();
        Deck deck = Deck.builder().deckId(1L).user(owner).mode("FLASHCARD").visibility(Deck.VISIBILITY_PRIVATE).build();
        when(deckService.editableDeck(100L, 1L)).thenReturn(deck);
        when(importRepository.save(any(CardImport.class))).thenAnswer(inv -> {
            CardImport ci = inv.getArgument(0);
            ci.setImportId(77L);
            ci.setStatus("PENDING");
            return ci;
        });

        MockMultipartFile csv = new MockMultipartFile("file", "cards.csv", "text/csv",
                "Front,Back\nJVM,Java Virtual Machine\nJDK,Java Development Kit\n".getBytes());

        CardImportService.Started started;
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            started = service.start(100L, 1L, csv);
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
        assertEquals(77L, started.importId());
        assertEquals(2, started.totalRows());

        CardImport job = CardImport.builder().importId(77L).deckId(1L).status("PENDING").totalRows(2).build();
        when(importRepository.findById(77L)).thenReturn(Optional.of(job));
        when(deckRepository.findForUpdate(1L)).thenReturn(Optional.of(deck));
        when(cardRepository.maxPosition(1L)).thenReturn(0);

        service.process(77L);
        assertEquals("COMPLETED", job.getStatus());
        assertEquals(2, job.getSuccessCount());
        verify(cardRepository).saveAll(anyList());
    }

    @Test
    @DisplayName("[Normal] start - parses XLSX workbook via readXlsx and cellText")
    void start_whenValidXlsx_shouldParseWorkbookAndQueueJob() throws Exception {
        User owner = User.builder().userId(100L).build();
        Deck deck = Deck.builder().deckId(1L).user(owner).mode("FLASHCARD").visibility(Deck.VISIBILITY_PRIVATE).build();
        when(deckService.editableDeck(100L, 1L)).thenReturn(deck);
        when(importRepository.save(any(CardImport.class))).thenAnswer(inv -> {
            CardImport ci = inv.getArgument(0);
            ci.setImportId(78L);
            ci.setStatus("PENDING");
            return ci;
        });

        byte[] xlsxBytes;
        try (org.apache.poi.xssf.usermodel.XSSFWorkbook wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook();
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            org.apache.poi.ss.usermodel.Sheet sheet = wb.createSheet("Cards");
            org.apache.poi.ss.usermodel.Row h = sheet.createRow(0);
            h.createCell(0).setCellValue("Front");
            h.createCell(1).setCellValue("Back");
            org.apache.poi.ss.usermodel.Row r1 = sheet.createRow(1);
            r1.createCell(0).setCellValue("JVM");
            r1.createCell(1).setCellValue("Java Virtual Machine");
            org.apache.poi.ss.usermodel.Row r2 = sheet.createRow(2);
            r2.createCell(0).setCellValue(123);
            r2.createCell(1).setCellValue(true);
            wb.write(out);
            xlsxBytes = out.toByteArray();
        }
        MockMultipartFile xlsx = new MockMultipartFile("file", "cards.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", xlsxBytes);

        CardImportService.Started started;
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            started = service.start(100L, 1L, xlsx);
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
        assertEquals(78L, started.importId());
        assertEquals(2, started.totalRows());
    }
}
