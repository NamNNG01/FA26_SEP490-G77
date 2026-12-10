package com.examprep.services;

import com.examprep.ai.AiClient;
import com.examprep.ai.AiRequest;
import com.examprep.ai.AiResponse;
import com.examprep.dto.ExamAiDraftResponse;
import com.examprep.dto.ExamAiRequest;
import com.examprep.entities.AiUsageLog;
import com.examprep.entities.Course;
import com.examprep.entities.User;
import com.examprep.exceptions.BadRequestException;
import com.examprep.exceptions.BaseException;
import com.examprep.exceptions.ResourceNotFoundException;
import com.examprep.repositories.CourseManagerRepository;
import com.examprep.repositories.CourseRepository;
import com.examprep.repositories.ModuleRepository;
import com.examprep.repositories.QuestionRepository;
import com.examprep.security.UserPrincipal;
import com.examprep.util.validation.QuestionValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("ExamAiServiceImpl Unit Tests")
class ExamAiServiceTest {

    @Mock
    private CourseRepository courseRepository;
    @Mock
    private CourseManagerRepository courseManagerRepository;
    @Mock
    private ModuleRepository moduleRepository;
    @Mock
    private QuestionRepository questionRepository;
    @Mock
    private QuestionValidator questionValidator;
    @Mock
    private Validator validator;
    @Mock
    private AiClient aiClient;
    @Mock
    private ManagerAiQuotaService managerAiQuotaService;
    @Mock
    private PlatformTransactionManager transactionManager;

    private ObjectMapper objectMapper;
    private ExamAiServiceImpl examAiService;
    private UserPrincipal adminUser;
    private UserPrincipal managerUser;
    private User managerEntity;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        lenient().when(managerAiQuotaService.reserveExamGeneration(any(), any(), anyInt(), anyLong(), anyInt()))
                .thenReturn(AiUsageLog.builder().reservedTokens(40000).logId(1L).build());
        examAiService = new ExamAiServiceImpl(
                courseRepository,
                courseManagerRepository,
                moduleRepository,
                questionRepository,
                questionValidator,
                objectMapper,
                validator,
                aiClient,
                managerAiQuotaService,
                transactionManager
        );
        ReflectionTestUtils.setField(examAiService, "timeoutMillis", 90_000L);
        ReflectionTestUtils.setField(examAiService, "materialTimeoutMillis", 120_000L);
        ReflectionTestUtils.setField(examAiService, "dailyLimit", 20);

        adminUser = UserPrincipal.builder().id(1L).role(User.ROLE_ADMIN).build();
        managerUser = UserPrincipal.builder().id(10L).role(User.ROLE_COURSE_MANAGER).build();
        managerEntity = User.builder().userId(10L).roleName(User.ROLE_COURSE_MANAGER).build();
    }

    private String buildQuestionsJson(int from, int count) {
        StringBuilder sb = new StringBuilder("{\"title\":\"T\",\"description\":\"D\",\"questions\":[");
        for (int i = from; i < from + count; i++) {
            if (i > from) {
                sb.append(",");
            }
            sb.append("""
                    {"content":"Question %d?","questionType":"SINGLE_CHOICE","difficulty":"EASY","defaultPoints":1,
                     "explanation":"x","questionMetadata":{"skillTag":"t"},
                     "options":[{"optionText":"A","isCorrect":true,"orderIndex":0},
                                {"optionText":"B","isCorrect":false,"orderIndex":1},
                                {"optionText":"C","isCorrect":false,"orderIndex":2}]}""".formatted(i));
        }
        sb.append("]}");
        return sb.toString();
    }

    @Test
    @DisplayName("[Normal] generate - tops up missing slot when AI returns one question short")
    void generate_whenModelReturnsOneShort_shouldTopUpMissingSlot() throws Exception {
        // Arrange
        Course course = Course.builder().courseId(1L).title("Java").description("Core").manager(User.builder().userId(1L).build()).build();
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(aiClient.complete(any())).thenReturn(
                AiResponse.builder().text(buildQuestionsJson(0, 9)).build(),
                AiResponse.builder().text(buildQuestionsJson(9, 1)).build()
        );
        ExamAiRequest request = new ExamAiRequest(
                1L, null, null, 10,
                Map.of("EASY", 10),
                List.of(new ExamAiRequest.TypeCount("SINGLE_CHOICE", 10)),
                30, "en", null
        );

        // Act
        ExamAiDraftResponse draft = examAiService.generate(adminUser, request);

        // Assert
        assertNotNull(draft);
        assertEquals(10, draft.questions().size());
        assertTrue(draft.warnings().isEmpty(), draft.warnings().toString());
        ArgumentCaptor<AiRequest> calls = ArgumentCaptor.forClass(AiRequest.class);
        verify(aiClient, times(2)).complete(calls.capture());
        assertEquals(10, objectMapper.readTree(calls.getAllValues().get(0).getPrompt()).path("questionPlan").size());
        assertEquals(1, objectMapper.readTree(calls.getAllValues().get(1).getPrompt()).path("questionCount").asInt());
    }

    @Test
    @DisplayName("[Normal] generate - succeeds for course owner with full count on first call")
    void generate_whenCourseOwnerRequestsExactCount_shouldReturnAllQuestionsInOneCall() {
        // Arrange
        Course course = Course.builder().courseId(1L).title("Java").description("Core").manager(managerEntity).build();
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(aiClient.complete(any())).thenReturn(AiResponse.builder().text(buildQuestionsJson(0, 3)).build());
        ExamAiRequest request = new ExamAiRequest(
                1L, null, null, 3,
                Map.of("EASY", 3),
                List.of(new ExamAiRequest.TypeCount("SINGLE_CHOICE", 3)),
                15, "en", null
        );

        // Act
        ExamAiDraftResponse draft = examAiService.generate(managerUser, request);

        // Assert
        assertNotNull(draft);
        assertEquals(3, draft.questions().size());
        verify(aiClient, times(1)).complete(any());
    }

    @Test
    @DisplayName("[Abnormal] generate - throws ResourceNotFoundException when course does not exist")
    void generate_whenCourseNotFound_shouldThrowResourceNotFound() {
        // Arrange
        when(courseRepository.findById(999L)).thenReturn(Optional.empty());
        ExamAiRequest request = new ExamAiRequest(
                999L, null, null, 2,
                Map.of("EASY", 2),
                List.of(new ExamAiRequest.TypeCount("SINGLE_CHOICE", 2)),
                15, "en", null
        );

        // Act & Assert
        assertThrows(ResourceNotFoundException.class, () -> examAiService.generate(managerUser, request));
        verify(aiClient, never()).complete(any());
    }

    @Test
    @DisplayName("[Abnormal] generate - throws FORBIDDEN when user does not manage course")
    void generate_whenUserNotManager_shouldThrowForbidden() {
        // Arrange
        User otherManager = User.builder().userId(99L).build();
        Course course = Course.builder().courseId(1L).manager(otherManager).build();
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(courseManagerRepository.existsByCourseCourseIdAndUserUserId(1L, 10L)).thenReturn(false);
        ExamAiRequest request = new ExamAiRequest(
                1L, null, null, 2,
                Map.of("EASY", 2),
                List.of(new ExamAiRequest.TypeCount("SINGLE_CHOICE", 2)),
                15, "en", null
        );

        // Act & Assert
        assertThrows(BaseException.class, () -> examAiService.generate(managerUser, request));
        verify(aiClient, never()).complete(any());
    }

    @Test
    @DisplayName("[Boundary] generateFromMaterial - rejects blank material text")
    void generateFromMaterial_whenMaterialIsBlank_shouldThrowBadRequest() {
        // Arrange
        ExamAiRequest request = new ExamAiRequest(
                1L, null, null, 2,
                Map.of("EASY", 2),
                List.of(new ExamAiRequest.TypeCount("SINGLE_CHOICE", 2)),
                15, "en", null
        );

        // Act & Assert
        BaseException ex = assertThrows(BaseException.class,
                () -> examAiService.generateFromMaterial(managerUser, request, "   ", "notes.pdf"));
        assertEquals("VALIDATION_ERROR", ex.getResponseCode().getCode());
        verify(aiClient, never()).complete(any());
    }

    @Test
    @DisplayName("[Normal] plan - zips question types with difficulty counts in order")
    void plan_whenTypesAndDifficultiesGiven_shouldZipInOrder() {
        // Arrange
        Map<String, Integer> types = new LinkedHashMap<>();
        types.put("SINGLE_CHOICE", 2);
        types.put("ESSAY", 1);
        Map<String, Integer> difficulties = Map.of("EASY", 2, "HARD", 1, "MEDIUM", 0);

        // Act
        List<Map<String, String>> plan = ExamAiServiceImpl.plan(types, difficulties);

        // Assert
        assertEquals(List.of(
                Map.of("questionType", "SINGLE_CHOICE", "difficulty", "EASY"),
                Map.of("questionType", "SINGLE_CHOICE", "difficulty", "EASY"),
                Map.of("questionType", "ESSAY", "difficulty", "HARD")
        ), plan);
    }

    @Test
    @DisplayName("[Normal] generate - parses ESSAY rubric and CODE testCases with quota allocation")
    void generate_whenEssayAndCode_shouldNormalizeRubricAndCodeConfig() {
        ExamAiRequest request = new ExamAiRequest(
                1L, null, "Algorithms", 2,
                Map.of("MEDIUM", 1, "HARD", 1),
                List.of(
                        new ExamAiRequest.TypeCount("ESSAY", 1),
                        new ExamAiRequest.TypeCount("CODE", 1)
                ),
                15, "en", null
        );
        String essayAndCodeJson = """
                {
                  "questions": [
                    {
                      "questionType": "ESSAY",
                      "difficulty": "MEDIUM",
                      "content": "Explain binary search complexity.",
                      "defaultPoints": 5,
                      "essayGradingRubric": {
                        "maxWords": 300,
                        "criteria": [{"name": "Analysis", "weight": 100}]
                      }
                    },
                    {
                      "questionType": "CODE",
                      "difficulty": "HARD",
                      "content": "Implement two sum.",
                      "codeConfig": {"allowedLanguages": ["PYTHON"], "codeTemplate": "def solve(): pass", "timeLimitMs": 2000, "memoryLimitKb": 65536},
                      "testCases": [
                        {"inputData": "1 2", "expectedOutput": "3", "hidden": false},
                        {"inputData": "2 3", "expectedOutput": "5", "hidden": true},
                        {"inputData": "0 0", "expectedOutput": "0", "hidden": true}
                      ]
                    }
                  ]
                }
                """;
        Course course = Course.builder().courseId(1L).title("Java").manager(managerEntity).build();
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(aiClient.complete(any())).thenReturn(AiResponse.builder().text(essayAndCodeJson).inputTokens(100).outputTokens(200).build());

        ExamAiDraftResponse res = examAiService.generate(managerUser, request);
        assertEquals(2, res.questions().size());
        assertEquals("ESSAY", res.questions().get(0).questionType());
        assertEquals("CODE", res.questions().get(1).questionType());
        assertNotNull(res.questions().get(1).codeConfig());
        assertEquals(3, res.questions().get(1).testCases().size());
    }

    @Test
    @DisplayName("[Normal] generate - parses FILL_BLANK, MATCHING, and ORDERING answer keys")
    void generate_whenFillBlankMatchingAndOrdering_shouldNormalizeAnswerKeys() {
        ExamAiRequest request = new ExamAiRequest(
                1L, null, "Core Java", 3,
                Map.of("EASY", 1, "MEDIUM", 1, "HARD", 1),
                List.of(
                        new ExamAiRequest.TypeCount("FILL_BLANK", 1),
                        new ExamAiRequest.TypeCount("MATCHING", 1),
                        new ExamAiRequest.TypeCount("ORDERING", 1)
                ),
                15, "en", null
        );
        String jsonPayload = """
                {
                  "questions": [
                    {
                      "questionType": "FILL_BLANK",
                      "difficulty": "EASY",
                      "content": "Java runs on {{1}}.",
                      "answerKey": {"blanks": [{"index": 1, "accepted": ["JVM", "jvm"]}]}
                    },
                    {
                      "questionType": "MATCHING",
                      "difficulty": "MEDIUM",
                      "content": "Match terms.",
                      "answerKey": {"pairs": [{"left": "List", "right": "ArrayList"}, {"left": "Map", "right": "HashMap"}]}
                    },
                    {
                      "questionType": "ORDERING",
                      "difficulty": "HARD",
                      "content": "Order lifecycle.",
                      "options": [
                        {"key": "A", "optionText": "Compile", "orderIndex": 1},
                        {"key": "B", "optionText": "Load", "orderIndex": 2},
                        {"key": "C", "optionText": "Execute", "orderIndex": 3}
                      ],
                      "answerKey": {"correctOrder": ["A", "B", "C"]}
                    }
                  ]
                }
                """;
        Course course = Course.builder().courseId(1L).title("Java").manager(managerEntity).build();
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(aiClient.complete(any())).thenReturn(AiResponse.builder().text(jsonPayload).inputTokens(120).outputTokens(180).build());

        ExamAiDraftResponse res = examAiService.generate(managerUser, request);
        assertEquals(3, res.questions().size());
        assertEquals("FILL_BLANK", res.questions().get(0).questionType());
        assertEquals("MATCHING", res.questions().get(1).questionType());
        assertEquals("ORDERING", res.questions().get(2).questionType());
    }

    @Test
    @DisplayName("[Normal] generateFromMaterial - generates draft questions from study material text")
    void generateFromMaterial_whenValidText_shouldReturnDrafts() {
        ExamAiRequest request = new ExamAiRequest(
                1L, null, "Notes", 2,
                Map.of("EASY", 2),
                List.of(new ExamAiRequest.TypeCount("SINGLE_CHOICE", 2)),
                15, "en", null
        );
        Course course = Course.builder().courseId(1L).title("Java").manager(managerEntity).build();
        when(courseRepository.findById(1L)).thenReturn(Optional.of(course));
        when(aiClient.complete(any())).thenReturn(AiResponse.builder()
                .text(buildQuestionsJson(0, 2)).inputTokens(100).outputTokens(80).build());

        ExamAiDraftResponse res = examAiService.generateFromMaterial(
                managerUser, request, "Java supports encapsulation, inheritance, and polymorphism.", "oop.pdf");
        assertEquals(2, res.questions().size());
        assertEquals("oop.pdf", res.fileName());
    }
}
