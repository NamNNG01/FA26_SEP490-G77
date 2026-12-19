package com.examprep.services;

import com.examprep.dto.QuestionGroupResponse;
import com.examprep.dto.question.*;
import com.examprep.entities.Question;
import com.examprep.entities.User;
import com.examprep.security.UserPrincipal;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

public interface QuestionService {
    default Page<QuestionListItemDto> getQuestions(Long courseId, Long moduleId, Long groupId, String groupType, String questionType, List<String> questionTypes,
                                                   String difficulty, String status, String approvalStatus, String creatorRole,
                                                   String source, Long createdBy, String search,
                                                   Pageable pageable, UserPrincipal currentUser) {
        return getQuestions(courseId, moduleId, groupId, groupType, questionType, questionTypes, difficulty, status,
                approvalStatus, creatorRole, source, createdBy, search, null, pageable, currentUser);
    }

    Page<QuestionListItemDto> getQuestions(Long courseId, Long moduleId, Long groupId, String groupType, String questionType, List<String> questionTypes,
                                          String difficulty, String status, String approvalStatus, String creatorRole,
                                          String source, Long createdBy, String search, List<Long> ids,
                                          Pageable pageable, UserPrincipal currentUser);


    List<QuestionDetailDto> createQuestionsBatch(Long courseId, Long moduleId, List<QuestionCreateRequest> requests, User currentUser);

    QuestionGroupBatchCreateResponse createGroupWithQuestions(QuestionGroupBatchCreateRequest request, User currentUser);

    QuestionGroupResponse publishGroupQuestions(Long groupId, User currentUser);

    default QuestionDetailDto createQuestion(QuestionCreateRequest request, User currentUser) {
        List<QuestionDetailDto> created = createQuestionsBatch(request.getCourseId(), request.getModuleId(), List.of(request), currentUser);
        return created.isEmpty() ? null : created.get(0);
    }

    String contentHash(QuestionCreateRequest request);

    QuestionDetailDto getQuestionById(Long id, User currentUser);

    QuestionDetailDto updateQuestion(Long id, QuestionUpdateRequest request, User currentUser);

    /** Same rules as {@link #updateQuestion} but also on an ACTIVE / ARCHIVED question: a reported-issue fix. */
    QuestionDetailDto correctQuestion(Long id, QuestionUpdateRequest request);

    void deleteQuestion(Long id, User currentUser);

    QuestionDetailDto duplicateQuestion(Long id, User currentUser);

    QuestionDetailDto updateQuestionStatus(Long id, QuestionStatusRequest request, User currentUser);

    List<QuestionDetailDto> batchUpdateStatus(QuestionBatchStatusRequest request, User currentUser);

    /** A CODE question's stored settings (null for other types or when none are stored). */
    CodeConfigDto codeConfigOf(Question question);

    /** A CODE question's test cases in order, hidden ones included (null for other types). */
    List<TestCaseDto> testCasesOf(Question question);

}
