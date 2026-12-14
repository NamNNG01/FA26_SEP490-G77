package com.examprep.dto.question;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class QuestionUpdateRequest {
    private Long moduleId;
    private Long groupId;
    private String questionType;
    private String difficulty;
    private String status;
    private String content;
    private String explanation;
    private Object questionMetadata;
    private Object answerKey;
    private Object essayGradingRubric;
    private List<AnswerOptionDto> options;
    private CodeConfigDto codeConfig;
    private List<TestCaseDto> testCases;
    private Long lockVersion;

    /** True once moduleId was set, so an explicit {@code "moduleId": null} moves the question to General and an omitted one keeps it. */
    @JsonIgnore
    private boolean moduleIdPresent;

    /** True once groupId was set, so an explicit {@code "groupId": null} detaches the group and a missing one keeps it. */
    @JsonIgnore
    private boolean groupIdPresent;

    public void setModuleId(Long moduleId) {
        this.moduleId = moduleId;
        this.moduleIdPresent = true;
    }

    public void setGroupId(Long groupId) {
        this.groupId = groupId;
        this.groupIdPresent = true;
    }

    public static class QuestionUpdateRequestBuilder {
        public QuestionUpdateRequestBuilder moduleId(Long moduleId) {
            this.moduleId = moduleId;
            this.moduleIdPresent = true;
            return this;
        }

        public QuestionUpdateRequestBuilder groupId(Long groupId) {
            this.groupId = groupId;
            this.groupIdPresent = true;
            return this;
        }
    }
}
