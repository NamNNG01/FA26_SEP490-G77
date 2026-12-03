package com.examprep.dto;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public enum ResponseCode {
    SUCCESS(HttpStatus.OK, "SUCCESS", "Request processed successfully"),
    CREATED(HttpStatus.CREATED, "CREATED", "Resource created successfully"),
    NO_CONTENT(HttpStatus.NO_CONTENT, "NO_CONTENT", "No content to return"),

    // 4xx Client Errors
    BAD_REQUEST(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "Bad request"),
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication required or invalid token"),
    ACCOUNT_LOCKED(HttpStatus.LOCKED, "ACCOUNT_LOCKED", "Account is temporarily locked due to too many failed sign-in attempts."),
    FORBIDDEN(HttpStatus.FORBIDDEN, "FORBIDDEN", "Access denied."),
    RESOURCE_NOT_FOUND(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", "Requested resource was not found"),
    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED", "HTTP method not supported"),
    TOO_MANY_REQUESTS(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_REQUESTS", "Too many requests"),
    CONFLICT(HttpStatus.CONFLICT, "RESOURCE_CONFLICT", "Resource already exists or state conflict"),
    VALIDATION_ERROR(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Request payload validation failed"),
    /** Same business code as {@link #VALIDATION_ERROR} but for a payload the server understands and refuses (SA-01: exam has no questions). */
    UNPROCESSABLE_VALIDATION_ERROR(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR", "Request payload validation failed"),
    /** SA-01: student already owns an IN_PROGRESS attempt of this exam. {@code data} carries {@code activeAttemptId} and {@code deadlineAt}. */
    ATTEMPT_IN_PROGRESS(HttpStatus.CONFLICT, "ATTEMPT_IN_PROGRESS", "An attempt is already in progress for this exam"),
    /** SA-Practice: attempt is not in progress when checking answer. */
    ATTEMPT_NOT_IN_PROGRESS(HttpStatus.CONFLICT, "ATTEMPT_NOT_IN_PROGRESS", "Attempt is not in progress"),
    /** SA-Practice: attempt exam is not a practice exam. */
    NOT_A_PRACTICE_EXAM(HttpStatus.FORBIDDEN, "NOT_A_PRACTICE_EXAM", "This endpoint is only available for practice exams"),
    /** SA-01: the exam links questions that are no longer ACTIVE/APPROVED (or were deleted). */
    EXAM_INVALID_QUESTIONS(HttpStatus.CONFLICT, "EXAM_INVALID_QUESTIONS", "Some questions of this exam are no longer valid"),
    /** SA-05: the attempt has not been submitted yet, so no result exists. */
    ATTEMPT_NOT_SUBMITTED(HttpStatus.CONFLICT, "ATTEMPT_NOT_SUBMITTED", "Attempt has not been submitted yet"),
    /** SA-03: the deadline passed, the server already auto-submitted the attempt. */
    ATTEMPT_EXPIRED(HttpStatus.GONE, "ATTEMPT_EXPIRED", "The attempt deadline has passed"),
    AI_RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "AI_RATE_LIMITED", "AI daily quota exceeded"),
    AI_UPSTREAM_ERROR(HttpStatus.BAD_GATEWAY, "AI_UPSTREAM_ERROR", "AI provider could not generate a draft"),
    AI_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, "AI_TIMEOUT", "AI generation timed out"),
    QUOTA_EXCEEDED(HttpStatus.PAYMENT_REQUIRED, "QUOTA_EXCEEDED", "Not enough AI quota"),
    INVALID_DISCOUNT_CODE(HttpStatus.BAD_REQUEST, "INVALID_DISCOUNT_CODE", "Discount code is not valid"),
    COURSE_NOT_FREE(HttpStatus.CONFLICT, "COURSE_NOT_FREE", "Use checkout to enroll in this course"),
    ALREADY_ENROLLED(HttpStatus.CONFLICT, "ALREADY_ENROLLED", "Already enrolled in this course"),
    DUPLICATE_REQUEST(HttpStatus.CONFLICT, "DUPLICATE_REQUEST", "A matching request is already processing"),
    NOTHING_TO_GRADE(HttpStatus.CONFLICT, "NOTHING_TO_GRADE", "No question can be graded"),
    UNSUPPORTED_FILE_TYPE(HttpStatus.BAD_REQUEST, "UNSUPPORTED_FILE_TYPE", "Unsupported file type"),
    /** MQ-01: a material over 20MB, rejected at the multipart boundary. */
    FILE_TOO_LARGE(HttpStatus.BAD_REQUEST, "FILE_TOO_LARGE", "File is too large"),
    /** FC-07: a flashcard import over 5MB, rejected by the service. */
    PAYLOAD_TOO_LARGE(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE", "File is too large"),
    /** MQ-01: the student already holds the maximum number of materials. */
    MATERIAL_LIMIT_REACHED(HttpStatus.UNPROCESSABLE_ENTITY, "MATERIAL_LIMIT_REACHED", "Material limit reached"),
    /** MQ-01: the student's cumulative material storage would exceed the per-account quota. */
    STORAGE_QUOTA_EXCEEDED(HttpStatus.UNPROCESSABLE_ENTITY, "STORAGE_QUOTA_EXCEEDED", "Account storage quota exceeded"),
    PAYMENT_PROVIDER_ERROR(HttpStatus.BAD_GATEWAY, "PAYMENT_PROVIDER_ERROR", "Payment provider could not create checkout"),
    CODE_EXECUTION_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "CODE_EXECUTION_UNAVAILABLE", "Code execution service is unavailable"),
    /** MQ-03: reservation did not fit; {@code data} carries estimated/available/quota token counts. */
    AI_QUOTA_EXCEEDED(HttpStatus.TOO_MANY_REQUESTS, "QUOTA_EXCEEDED", "Not enough AI quota"),
    /** CD-04/CD-05: the requested language is not enabled for this question. */
    UNSUPPORTED_LANGUAGE(HttpStatus.BAD_REQUEST, "UNSUPPORTED_LANGUAGE", "Programming language is not supported"),
    /** MQ-01: the configured file store rejected the upload. */
    STORAGE_ERROR(HttpStatus.BAD_GATEWAY, "STORAGE_ERROR", "File storage is unavailable"),
    /** API 31: the flashcard reservation did not fit the caller's AI quota. */
    FLASHCARD_QUOTA_EXCEEDED(HttpStatus.PAYMENT_REQUIRED, "AI_QUOTA_EXCEEDED", "Not enough AI quota"),
    /** API 31: more than 5 flashcard generations per minute for one user. */
    FLASHCARD_RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Too many generation requests"),
    /** API 31: a material file that is not pdf/docx/txt (the shared UNSUPPORTED_FILE_TYPE enum is 400). */
    FLASHCARD_UNSUPPORTED_FILE_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_FILE_TYPE", "Unsupported file type"),
    /** API 32: the generation does not exist or belongs to another user (existence is not leaked). */
    FLASHCARD_GENERATION_NOT_FOUND(HttpStatus.NOT_FOUND, "GENERATION_NOT_FOUND", "Generation not found"),

    /** MP-01..MP-12: the practice session does not exist or belongs to another student. */
    PRACTICE_SESSION_NOT_FOUND(HttpStatus.NOT_FOUND, "PRACTICE_SESSION_NOT_FOUND", "Practice session not found"),
    /** MP-02: the module holds no question the student may practise, so no session can be started. */
    PRACTICE_NO_QUESTIONS(HttpStatus.UNPROCESSABLE_ENTITY, "NO_PRACTICE_QUESTIONS", "This module has no question available for practice"),

    // Domain Specific Errors
    EXAM_NOT_FOUND(HttpStatus.NOT_FOUND, "EXAM_NOT_FOUND", "Exam with the specified ID does not exist"),
    EXAM_ALREADY_SUBMITTED(HttpStatus.BAD_REQUEST, "EXAM_ALREADY_SUBMITTED", "This exam attempt has already been submitted"),
    EXAM_SESSION_EXPIRED(HttpStatus.BAD_REQUEST, "EXAM_SESSION_EXPIRED", "Exam attempt time limit has expired"),
    QUESTION_NOT_FOUND(HttpStatus.NOT_FOUND, "QUESTION_NOT_FOUND", "Question not found"),
    USER_NOT_FOUND(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "User not found"),

    // 5xx Server Errors
    INTERNAL_SERVER_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_SERVER_ERROR", "An unexpected internal server error occurred");

    private final HttpStatus httpStatus;
    private final String code;
    private final String message;

    ResponseCode(HttpStatus httpStatus, String code, String message) {
        this.httpStatus = httpStatus;
        this.code = code;
        this.message = message;
    }
}
