package com.examprep.dto.student;

import com.examprep.dto.StudentAiResponse;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.*;

import java.time.Instant;
import java.util.List;

/** AI-01..04 bodies. "category" fields carry module ids/titles (a course has one category; modules are its topics). */
public final class PersonalizationDtos {
    private PersonalizationDtos() {}

    public record SmartRequest(@NotNull @Positive Long courseId,
                               @Min(1) @Max(100) Integer questionCount,
                               @Min(1) @Max(180) Integer durationMinutes,
                               @Size(max = 2000) String context,
                               /** Name the student gives the exam; blank falls back to "Smart practice exam". */
                               @Size(max = 255) String title,
                               @Pattern(regexp = "QUIZ|ESSAY|CODE") String examType) {
        public SmartRequest(Long courseId, Integer questionCount, Integer durationMinutes, String context, String title) {
            this(courseId, questionCount, durationMinutes, context, title, null);
        }
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record CategoryAccuracy(Long categoryId, String name, int accuracy, int questionCount) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Analysis(int totalAttempts, List<CategoryAccuracy> weakCategories, List<CategoryAccuracy> strongCategories) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record StrategyBreakdown(int weakPercent, int developingPercent, int strongPercent) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record SmartStarted(String jobId, String status, Analysis analysis, boolean earlyAnalysis) {
        public SmartStarted(String jobId, String status, Analysis analysis) {
            this(jobId, status, analysis, false);
        }
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record SmartStatus(String jobId, String status, Long examId, Integer questionCount, List<String> focusAreas,
                              String estimatedDifficulty, String selectionReason, StrategyBreakdown strategyBreakdown,
                              boolean earlyAnalysis) {
        public SmartStatus(String jobId, String status, Long examId, Integer questionCount, List<String> focusAreas,
                           String estimatedDifficulty) {
            this(jobId, status, examId, questionCount, focusAreas, estimatedDifficulty, null, null, false);
        }
    }

    // ------------------------------------------------------------- AI-03

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Strength(Long categoryId, String name, int accuracy, String trend) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Weakness(Long categoryId, String name, int accuracy, String trend, String priority) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Recommendation(String type, Long refId, String title, String reason, String priority) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Recommendations(Instant generatedAt, String source, Long courseId, int overallReadiness,
                                  List<Strength> strengths, List<Weakness> weaknesses, List<Recommendation> recommendations,
                                  String message, StudentAiResponse.QuotaLeft quota) {}

    // ------------------------------------------------------------- AI-04

    public record WeaknessRequest(@NotNull @Positive Long courseId,
                                  @Pattern(regexp = "LAST_3_DAYS|LAST_7_DAYS|LAST_30_DAYS|ALL_TIME") String period) {}

    /**
     * frequency = how many of the analysed wrong answers (questionIds) show the pattern. refType DECK / EXAM / MODULE with
     * refId/refTitle is the course resource the suggestion points to, checked to exist; all three null when none fits.
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Mistake(String pattern, int frequency, String suggestion, List<Long> questionIds,
                          String refType, Long refId, String refTitle) {}

    /** totalQuestions/correctCount count distinct questions by their latest answer; enoughData = at least 3 of them. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record CategoryBreakdown(Long categoryId, String name, int totalQuestions, int correctCount, int accuracy, String trend,
                                    boolean enoughData, List<Mistake> commonMistakes) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record TypeBreakdown(String questionType, int accuracy, String trend) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record DifficultyBreakdown(String difficulty, int accuracy, int questionCount, String trend) {}

    /** A module with live questions the student has not answered in the period. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Topic(Long categoryId, String name) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ActionStep(String stepTitle, String description, String actionType, Long targetId, String buttonLabel) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record WeaknessReport(Instant generatedAt, String source, Long courseId, String period, String summary,
                                 List<CategoryBreakdown> categoryBreakdown, List<TypeBreakdown> questionTypeBreakdown,
                                 List<DifficultyBreakdown> difficultyBreakdown, List<Topic> notPracticedCategories,
                                 List<ActionStep> actionPlan, StudentAiResponse.QuotaLeft quota, boolean earlyAnalysis) {
        public WeaknessReport(Instant generatedAt, String source, Long courseId, String period, String summary,
                              List<CategoryBreakdown> categoryBreakdown, List<TypeBreakdown> questionTypeBreakdown,
                              List<DifficultyBreakdown> difficultyBreakdown, List<Topic> notPracticedCategories,
                              List<ActionStep> actionPlan, StudentAiResponse.QuotaLeft quota) {
            this(generatedAt, source, courseId, period, summary, categoryBreakdown, questionTypeBreakdown,
                    difficultyBreakdown, notPracticedCategories, actionPlan, quota, false);
        }
    }

    // ------------------------------------------------------------- insights (no AI)

    /**
     * One module over the course's practice bank: answered/correctCount by latest answer, coverage = share of the bank
     * answered, stillWrong = notebook questions not fixed yet, mastery NOT_STARTED / WEAK / LEARNING / STRONG / MASTERED,
     * priority 5..100 (higher = practise it sooner; the same weight a SMART practice exam splits by).
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ModuleInsight(Long categoryId, String name, int bankSize, int answered, int correctCount, int accuracy,
                                int coverage, String trend, int stillWrong, String mastery, int priority) {}

    /** readiness = half coverage + half accuracy; staleWrong = still-wrong questions not practised for 7 days. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Insights(Long courseId, int finishedAttempts, int readiness, int accuracy, int coverage, int answered,
                           int bankSize, int stillWrong, long staleWrong, List<ModuleInsight> modules,
                           List<DifficultyBreakdown> difficultyBreakdown, List<TypeBreakdown> questionTypeBreakdown) {}
}
