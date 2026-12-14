package com.examprep.services;

import com.examprep.dto.question.QuestionStatusRequest;
import com.examprep.entities.Category;
import com.examprep.entities.CodeQuestionConfig;
import com.examprep.entities.CodeTestCase;
import com.examprep.entities.Course;
import com.examprep.entities.Question;
import com.examprep.entities.User;
import com.examprep.exceptions.QuestionValidationException;
import com.examprep.util.validation.ValidationError;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Integration test for CODE question publish validation (uses SpringBootTest + H2).
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class QuestionPublishCodeIntegrationTest {

    @Autowired
    private EntityManager em;

    @Autowired
    private QuestionService questionService;

    @Test
    void activatingCodeQuestionWithConfigAndTestCasesPublishes() {
        User manager = courseManager();
        Course course = course(manager);
        Question question = codeQuestion(manager, course);
        codeConfig(question);
        testCase(question, "5", "5", false, 0);
        testCase(question, "12", "12", true, 1);
        em.flush();

        var detail = questionService.updateQuestionStatus(question.getQuestionId(),
                QuestionStatusRequest.builder().status("ACTIVE").build(), manager);

        assertEquals("ACTIVE", detail.getStatus());
        assertNotNull(detail.getCodeConfig(), "codeConfig must be hydrated from code_question_configs");
        assertEquals(2, detail.getTestCases().size());
    }

    @Test
    void activatingCodeQuestionWithoutTestCasesStillFails() {
        User manager = courseManager();
        Course course = course(manager);
        Question question = codeQuestion(manager, course);
        codeConfig(question);
        em.flush();

        QuestionValidationException error = assertThrows(QuestionValidationException.class,
                () -> questionService.updateQuestionStatus(question.getQuestionId(),
                        QuestionStatusRequest.builder().status("ACTIVE").build(), manager));

        List<String> paths = error.getErrors().stream().map(ValidationError::getPath).toList();
        assertTrue(paths.contains("testCases"), "missing fixtures must still be rejected: " + paths);
        assertEquals("INACTIVE", question.getStatus());
    }

    private User courseManager() {
        User user = User.builder().email(UUID.randomUUID() + "@example.com").fullName("Manager")
                .passwordHash("test").roleName(User.ROLE_COURSE_MANAGER).build();
        em.persist(user);
        return user;
    }

    private Course course(User manager) {
        Category cat = Category.builder().name("Cat " + UUID.randomUUID())
                .slug("cat-" + UUID.randomUUID()).build();
        em.persist(cat);
        Course c = Course.builder().categoryId(cat.getCategoryId()).manager(manager)
                .title("Code course").slug("code-" + UUID.randomUUID())
                .price(BigDecimal.ZERO).isPublished(true).build();
        em.persist(c);
        return c;
    }

    private Question codeQuestion(User author, Course course) {
        Question question = Question.builder().course(course).createdBy(author).questionType("CODE")
                .difficulty("MEDIUM").content("Print the number read from stdin")
                .aiExplanation("Read the integer from stdin and print it directly.").status("INACTIVE")
                .approvalStatus("APPROVED").build();
        em.persist(question);
        return question;
    }

    private void codeConfig(Question question) {
        Instant now = Instant.now();
        em.persist(CodeQuestionConfig.builder().questionId(question.getQuestionId())
                .allowedLanguages("[\"JAVA\"]").codeTemplate("public class Main {}")
                .timeLimitMs(5_000).memoryLimitKb(262_144).createdAt(now).updatedAt(now).build());
    }

    private void testCase(Question question, String input, String expected, boolean hidden, int order) {
        em.persist(CodeTestCase.builder().question(question).inputData(input).expectedOutput(expected)
                .hidden(hidden).orderIndex(order).createdAt(Instant.now()).build());
    }
}
