package com.examprep.ai;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared JSON schemas for AI structured-output grading workers so every grading worker enforces
 * identical criterion enum and array-length constraints.
 */
public final class AiGradingSchemas {
    private AiGradingSchemas() {}

    /** Builds the rubric grading JSON schema constrained to {@code criterionIds}. */
    public static Map<String, Object> rubricSchema(List<String> criterionIds) {
        Map<String, Object> criterionIdSchema = criterionIds.isEmpty()
                ? Map.of("type", "STRING")
                : Map.of("type", "STRING", "enum", criterionIds);

        Map<String, Object> criteriaArraySchema = new LinkedHashMap<>();
        criteriaArraySchema.put("type", "ARRAY");
        if (!criterionIds.isEmpty()) {
            criteriaArraySchema.put("minItems", criterionIds.size());
            criteriaArraySchema.put("maxItems", criterionIds.size());
        }
        criteriaArraySchema.put("items", Map.of(
                "type", "OBJECT",
                "properties", Map.of(
                        "criterionId", criterionIdSchema,
                        "points", Map.of("type", "NUMBER"),
                        "feedback", Map.of("type", "STRING")),
                "required", List.of("criterionId", "points", "feedback")));

        return Map.of(
                "type", "OBJECT",
                "properties", Map.of(
                        "criteria", criteriaArraySchema,
                        "overallFeedback", Map.of("type", "STRING")),
                "required", List.of("criteria", "overallFeedback"));
    }
}
