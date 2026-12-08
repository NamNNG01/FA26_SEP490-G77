package com.examprep.repositories;

import com.examprep.entities.Question;
import com.examprep.dto.IdCount;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@Repository
public interface QuestionRepository extends JpaRepository<Question, Long>, JpaSpecificationExecutor<Question> {

    @Override
    @EntityGraph(attributePaths = {"course", "module", "group", "createdBy"})
    Page<Question> findAll(Specification<Question> spec, Pageable pageable);

    @Query("SELECT q FROM Question q WHERE q.questionId = :id AND q.deletedAt IS NULL")
    Optional<Question> findActiveById(@Param("id") Long id);

    @Query("""
            SELECT q FROM Question q
            LEFT JOIN FETCH q.course c
            LEFT JOIN FETCH c.manager
            LEFT JOIN FETCH q.module m
            LEFT JOIN FETCH m.course
            LEFT JOIN FETCH q.group g
            LEFT JOIN FETCH g.course
            LEFT JOIN FETCH g.module gm
            LEFT JOIN FETCH gm.course
            WHERE q.questionId IN :ids AND q.deletedAt IS NULL
            """)
    List<Question> findActiveByIdsWithHierarchy(@Param("ids") Collection<Long> ids);

    // Questions a student may receive: active and approved, not just soft-deleted.
    @Query("""
    SELECT q
    FROM Question q
    WHERE q.questionId = :id
      AND q.deletedAt IS NULL
      AND q.status = 'ACTIVE'
      AND q.approvalStatus = 'APPROVED'
    """)
    Optional<Question> findDeliverableById(@Param("id") Long id);

    /**
     * MP-03: locks one question row. Module Practice uses it as the serialisation point when a brand
     * new {@code question_practice_progress} row has to be created, so two writers of the same
     * (student, module, question) cannot both insert and collide on the unique constraint.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT q FROM Question q WHERE q.questionId = :id")
    Optional<Question> lockById(@Param("id") Long id);

    @Query("SELECT COUNT(o) FROM AnswerOption o WHERE o.question.questionId = :questionId")
    long countOptionsByQuestionId(@Param("questionId") Long questionId);

    @Query("SELECT q.questionId FROM Question q WHERE q.course.courseId = :courseId " +
            "AND q.status = 'ACTIVE' AND q.approvalStatus = 'APPROVED' AND q.deletedAt IS NULL " +
            "AND q.sourceDocumentId IS NULL " +
            "AND NOT (COALESCE(q.source, '') = 'AI' AND COALESCE(q.creatorRole, '') = 'STUDENT') " +
            "AND (:questionType IS NULL OR q.questionType = :questionType) " +
            "AND (:difficulty IS NULL OR q.difficulty = :difficulty) " +
            "AND (:moduleId IS NULL OR q.module.moduleId = :moduleId)")
    List<Long> findActiveIdsByCriteria(@Param("courseId") Long courseId,
                                       @Param("questionType") String questionType,
                                       @Param("difficulty") String difficulty,
                                       @Param("moduleId") Long moduleId);

    @Query("SELECT q FROM Question q LEFT JOIN q.course qc LEFT JOIN q.module m LEFT JOIN q.group g LEFT JOIN g.module gm " +
            "WHERE q.status = 'ACTIVE' AND q.deletedAt IS NULL " +
            "AND q.sourceDocumentId IS NULL " +
            "AND NOT (COALESCE(q.source, '') = 'AI' AND COALESCE(q.creatorRole, '') = 'STUDENT') " +
            "AND (qc.courseId = :courseId OR m.course.courseId = :courseId OR (q.module IS NULL AND " +
            "(g.course.courseId = :courseId OR (g.course IS NULL AND gm.course.courseId = :courseId)))) " +
            "AND (:moduleId IS NULL OR m.moduleId = :moduleId OR (q.module IS NULL AND gm.moduleId = :moduleId)) " +
            "ORDER BY q.questionId")
    List<Question> findAiBank(@Param("courseId") Long courseId, @Param("moduleId") Long moduleId);

    @Query("SELECT q FROM Question q WHERE q.group.groupId = :groupId AND q.deletedAt IS NULL ORDER BY q.questionId ASC")
    List<Question> findByGroupGroupIdOrderByQuestionIdAsc(@Param("groupId") Long groupId);
    List<Question> findByModuleModuleId(Long moduleId);

    @Query("SELECT q FROM Question q LEFT JOIN q.course qc LEFT JOIN q.module m LEFT JOIN q.group g LEFT JOIN g.module gm " +
            "WHERE q.deletedAt IS NULL " +
            "AND q.sourceDocumentId IS NULL " +
            "AND NOT (COALESCE(q.source, '') = 'AI' AND COALESCE(q.creatorRole, '') = 'STUDENT') " +
            "AND (qc.courseId = :courseId OR m.course.courseId = :courseId OR (q.module IS NULL AND (g.course.courseId = :courseId OR (g.course IS NULL AND gm.course.courseId = :courseId)))) " +
            "AND (:moduleId IS NULL OR m.moduleId = :moduleId OR (q.module IS NULL AND gm.moduleId = :moduleId)) ORDER BY q.questionId")
    List<Question> findImportBank(@Param("courseId") Long courseId, @Param("moduleId") Long moduleId);
    boolean existsByModuleModuleId(Long moduleId);
    boolean existsByModuleCourseCourseId(Long courseId);
    boolean existsByCourseCourseIdOrModuleCourseCourseId(Long courseId, Long moduleCourseId);

    @Query("SELECT new com.examprep.dto.IdCount(q.module.moduleId, COUNT(q)) FROM Question q " +
            "WHERE q.module.moduleId IN :ids AND q.deletedAt IS NULL GROUP BY q.module.moduleId")
    List<IdCount> countByModules(@Param("ids") List<Long> ids);

    /** Questions students can see: approved and ACTIVE (CourseRepository.HAS_VISIBLE_MODULE_CONTENT). */
    @Query("SELECT new com.examprep.dto.IdCount(q.module.moduleId, COUNT(q)) FROM Question q " +
            "WHERE q.module.moduleId IN :ids AND q.deletedAt IS NULL AND q.approvalStatus = 'APPROVED' AND q.status = 'ACTIVE' " +
            "GROUP BY q.module.moduleId")
    List<IdCount> countPublicByModules(@Param("ids") List<Long> ids);

    @Query("""
            SELECT COUNT(dq) FROM Question dq LEFT JOIN dq.module dqm
            WHERE (dq.course.courseId = :courseId OR dqm.course.courseId = :courseId)
              AND dq.deletedAt IS NULL
              AND dq.sourceDocumentId IS NULL
              AND COALESCE(dq.creatorRole, 'MANAGER') <> 'STUDENT'
              AND dq.status <> 'ACTIVE'
            """)
    long countManagerDraftsByCourseId(@Param("courseId") Long courseId);

    @Query("SELECT q.group.groupId, COUNT(q) FROM Question q " +
            "WHERE q.group.groupId IN :groupIds AND q.deletedAt IS NULL " +
            "GROUP BY q.group.groupId")
    List<Object[]> countByGroupIds(@Param("groupIds") Collection<Long> groupIds);

    @Query("SELECT q.group.groupId, COUNT(q) FROM Question q " +
            "WHERE q.group.groupId IN :groupIds AND q.deletedAt IS NULL AND q.status = 'ACTIVE' " +
            "GROUP BY q.group.groupId")
    List<Object[]> countPublishedByGroupIds(@Param("groupIds") Collection<Long> groupIds);

    @Query("SELECT q.group.groupId, COUNT(q) FROM Question q " +
            "WHERE q.group.groupId IN :groupIds AND q.deletedAt IS NULL AND q.status = 'INACTIVE' " +
            "GROUP BY q.group.groupId")
    List<Object[]> countDraftByGroupIds(@Param("groupIds") Collection<Long> groupIds);

    @Query("SELECT DISTINCT q.questionType FROM Question q " +
            "WHERE q.group.groupId = :groupId AND q.deletedAt IS NULL")
    List<String> findDistinctQuestionTypesByGroupId(@Param("groupId") Long groupId);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE Question q SET q.group = null WHERE q.group.groupId = :groupId")
    int detachFromGroup(@Param("groupId") Long groupId);

    /** A deleted material no longer owns the questions generated from it. */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE Question q SET q.sourceDocumentId = null WHERE q.sourceDocumentId = :documentId")
    int clearSourceDocument(@Param("documentId") Long documentId);
    @Query("""
    SELECT q
    FROM Question q
    LEFT JOIN FETCH q.group g
    WHERE g.groupId IN :groupIds
      AND q.deletedAt IS NULL
    ORDER BY g.groupId, q.questionId
    """)
    List<Question> findAllByGroupIds(
            @Param("groupIds") Collection<Long> groupIds
    );
    List<Question> findAllByQuestionIdIn(Collection<Long> ids);

    @Query("SELECT q FROM Question q LEFT JOIN FETCH q.group WHERE q.questionId IN :ids")
    List<Question> findAllWithGroupByQuestionIdIn(@Param("ids") Collection<Long> ids);
    @Query("""
    SELECT DISTINCT q
    FROM Question q
    LEFT JOIN FETCH q.course c
    LEFT JOIN FETCH q.module m
    LEFT JOIN FETCH m.course
    LEFT JOIN FETCH q.group g
    LEFT JOIN FETCH g.course
    LEFT JOIN FETCH g.module gm
    LEFT JOIN FETCH gm.course
    WHERE q.questionId IN :ids
      AND q.deletedAt IS NULL
    """)
    List<Question> findActiveWithAccessRelationsByQuestionIdIn(
            @Param("ids") Collection<Long> ids
    );

    @Query("""
    SELECT DISTINCT q
    FROM Question q
    LEFT JOIN FETCH q.course c
    LEFT JOIN FETCH q.module m
    LEFT JOIN FETCH m.course
    LEFT JOIN FETCH q.group g
    LEFT JOIN FETCH g.course
    LEFT JOIN FETCH g.module gm
    LEFT JOIN FETCH gm.course
    WHERE q.questionId IN :ids
      AND q.deletedAt IS NULL
      AND q.status = 'ACTIVE'
      AND q.approvalStatus = 'APPROVED'
    """)
    List<Question> findDeliverableWithAccessRelationsByQuestionIdIn(
            @Param("ids") Collection<Long> ids
    );

    @Query("""
    SELECT o.question.questionId, COUNT(o)
    FROM AnswerOption o
    WHERE o.question.questionId IN :questionIds
    GROUP BY o.question.questionId
    """)
    List<Object[]> countOptionsByQuestionIds(
            @Param("questionIds") Collection<Long> questionIds
    );
    @Query("""
    SELECT q.questionId
    FROM Question q
    WHERE q.course.courseId = :courseId
      AND q.contentHash = :contentHash
      AND q.deletedAt IS NULL
      AND q.sourceDocumentId IS NULL
      AND NOT (COALESCE(q.source, '') = 'AI' AND COALESCE(q.creatorRole, '') = 'STUDENT')
      AND (:excludeQuestionId IS NULL OR q.questionId <> :excludeQuestionId)
    ORDER BY q.questionId
    """)
    List<Long> findDuplicateQuestionIds(
            @Param("courseId") Long courseId,
            @Param("contentHash") String contentHash,
            @Param("excludeQuestionId") Long excludeQuestionId,
            Pageable pageable
    );

    @Query("""
    SELECT q
    FROM Question q
    WHERE q.course.courseId = :courseId
      AND q.contentHash IN :contentHashes
      AND q.deletedAt IS NULL
      AND q.sourceDocumentId IS NULL
      AND NOT (COALESCE(q.source, '') = 'AI' AND COALESCE(q.creatorRole, '') = 'STUDENT')
    ORDER BY CASE WHEN q.status = 'ACTIVE' AND q.approvalStatus = 'APPROVED' THEN 0 ELSE 1 END, q.questionId
    """)
    List<Question> findActiveByCourseAndContentHashes(
            @Param("courseId") Long courseId,
            @Param("contentHashes") Collection<String> contentHashes
    );

    // Questions a RANDOM/MIXED exam rule could draw: publishable (active, approved) and matching the rule.
    // Student material-quiz questions live in the same course but are private to their owner, so the
    // drawable pool excludes every AI question generated from a source document or by a student.
    @Query("""
    SELECT COUNT(q)
    FROM Question q
    LEFT JOIN q.course c
    LEFT JOIN q.module m
    WHERE q.deletedAt IS NULL
      AND q.status = 'ACTIVE'
      AND q.approvalStatus = 'APPROVED'
      AND q.sourceDocumentId IS NULL
      AND NOT (COALESCE(q.source, '') = 'AI' AND COALESCE(q.creatorRole, '') = 'STUDENT')
      AND q.questionType = :questionType
      AND (c.courseId = :courseId OR m.course.courseId = :courseId)
      AND (:moduleId IS NULL OR m.moduleId = :moduleId)
      AND (:difficulty IS NULL OR q.difficulty = :difficulty)
    """)
    long countDrawable(
            @Param("courseId") Long courseId,
            @Param("moduleId") Long moduleId,
            @Param("questionType") String questionType,
            @Param("difficulty") String difficulty
    );

    /**
     * SA-01 draws RANDOM/MIXED papers from exactly the same pool {@link #countDrawable} validates
     * at publish time: publishable questions matching the exam rule, ordered so the draw is stable.
     */
    @Query("""
    SELECT q.questionId
    FROM Question q
    LEFT JOIN q.course c
    LEFT JOIN q.module m
    WHERE q.deletedAt IS NULL
      AND q.status = 'ACTIVE'
      AND q.approvalStatus = 'APPROVED'
      AND q.sourceDocumentId IS NULL
      AND NOT (COALESCE(q.source, '') = 'AI' AND COALESCE(q.creatorRole, '') = 'STUDENT')
      AND q.questionType = :questionType
      AND (c.courseId = :courseId OR m.course.courseId = :courseId)
      AND (:moduleId IS NULL OR m.moduleId = :moduleId)
      AND (:difficulty IS NULL OR q.difficulty = :difficulty)
    ORDER BY q.questionId
    """)
    List<Long> findDrawableIds(
            @Param("courseId") Long courseId,
            @Param("moduleId") Long moduleId,
            @Param("questionType") String questionType,
            @Param("difficulty") String difficulty
    );

    @Query("""
    SELECT q.contentHash
    FROM Question q
    WHERE q.course.courseId = :courseId
      AND q.contentHash IN :contentHashes
      AND q.deletedAt IS NULL
      AND q.sourceDocumentId IS NULL
      AND NOT (COALESCE(q.source, '') = 'AI' AND COALESCE(q.creatorRole, '') = 'STUDENT')
    """)
    Set<String> findExistingContentHashes(
            @Param("courseId") Long courseId,
            @Param("contentHashes") Collection<String> contentHashes
    );

    /**
     * MP-02 draws a Module Practice paper from the questions that belong to the module and that a
     * student may be given: publishable (active, approved), not soft-deleted and never a private
     * question generated from another student's material. Ordered so the persisted order is stable
     * before it is shuffled.
     */
    @Query("""
    SELECT q.questionId
    FROM Question q
    WHERE q.deletedAt IS NULL
      AND q.status = 'ACTIVE'
      AND q.approvalStatus = 'APPROVED'
      AND q.sourceDocumentId IS NULL
      AND NOT (COALESCE(q.source, '') = 'AI' AND COALESCE(q.creatorRole, '') = 'STUDENT')
      AND q.module.moduleId = :moduleId
    ORDER BY q.questionId
    """)
    List<Long> findPracticeDrawableIds(@Param("moduleId") Long moduleId);

    @Query("""
    SELECT q.questionId
    FROM Question q
    WHERE q.deletedAt IS NULL
      AND q.status = 'ACTIVE'
      AND q.approvalStatus = 'APPROVED'
      AND q.sourceDocumentId IS NULL
      AND NOT (COALESCE(q.source, '') = 'AI' AND COALESCE(q.creatorRole, '') = 'STUDENT')
      AND q.module.moduleId = :moduleId
      AND (:difficulty IS NULL OR q.difficulty = :difficulty)
      AND (:hasTypes = false OR q.questionType IN :questionTypes)
    ORDER BY q.questionId
    """)
    List<Long> findTargetDrawableIds(@Param("moduleId") Long moduleId,
                                     @Param("difficulty") String difficulty,
                                     @Param("hasTypes") boolean hasTypes,
                                     @Param("questionTypes") Collection<String> questionTypes);

    /** MP-01: how many questions of one module the student may practise, without loading them. */
    @Query("""
    SELECT COUNT(q)
    FROM Question q
    WHERE q.deletedAt IS NULL
      AND q.status = 'ACTIVE'
      AND q.approvalStatus = 'APPROVED'
      AND q.sourceDocumentId IS NULL
      AND NOT (COALESCE(q.source, '') = 'AI' AND COALESCE(q.creatorRole, '') = 'STUDENT')
      AND q.module.moduleId = :moduleId
    """)
    long countPracticeDrawable(@Param("moduleId") Long moduleId);

    // ------------------------------------------------------------------ General pool (no module)
    // A course's General pool is exactly its questions that are filed under no module; the rest of
    // the eligibility rule is identical to the module queries above.

    /**
     * MP-02 (General) draws a paper from the course's questions that carry no module and that a
     * student may be given: publishable, not soft-deleted and never a private material question.
     */
    @Query("""
    SELECT q.questionId
    FROM Question q
    WHERE q.deletedAt IS NULL
      AND q.status = 'ACTIVE'
      AND q.approvalStatus = 'APPROVED'
      AND q.sourceDocumentId IS NULL
      AND NOT (COALESCE(q.source, '') = 'AI' AND COALESCE(q.creatorRole, '') = 'STUDENT')
      AND q.course.courseId = :courseId
      AND q.module IS NULL
    ORDER BY q.questionId
    """)
    List<Long> findGeneralPracticeDrawableIds(@Param("courseId") Long courseId);

    @Query("""
    SELECT q.questionId
    FROM Question q
    WHERE q.deletedAt IS NULL
      AND q.status = 'ACTIVE'
      AND q.approvalStatus = 'APPROVED'
      AND q.sourceDocumentId IS NULL
      AND NOT (COALESCE(q.source, '') = 'AI' AND COALESCE(q.creatorRole, '') = 'STUDENT')
      AND q.course.courseId = :courseId
      AND q.module IS NULL
      AND (:difficulty IS NULL OR q.difficulty = :difficulty)
      AND (:hasTypes = false OR q.questionType IN :questionTypes)
    ORDER BY q.questionId
    """)
    List<Long> findGeneralTargetDrawableIds(@Param("courseId") Long courseId,
                                            @Param("difficulty") String difficulty,
                                            @Param("hasTypes") boolean hasTypes,
                                            @Param("questionTypes") Collection<String> questionTypes);

    /** MP-01 (General): how many module-less questions of one course the student may practise. */
    @Query("""
    SELECT COUNT(q)
    FROM Question q
    WHERE q.deletedAt IS NULL
      AND q.status = 'ACTIVE'
      AND q.approvalStatus = 'APPROVED'
      AND q.sourceDocumentId IS NULL
      AND NOT (COALESCE(q.source, '') = 'AI' AND COALESCE(q.creatorRole, '') = 'STUDENT')
      AND q.course.courseId = :courseId
      AND q.module IS NULL
    """)
    long countGeneralPracticeDrawable(@Param("courseId") Long courseId);

    // SE-01 cache write: never overwrites a manager explanation or a current AI one, and only for the version explained.
    @Modifying(flushAutomatically = true)
    @Query("""
            UPDATE Question q SET q.aiExplanation = :text, q.aiExplanationSource = 'AI', q.aiExplanationVersion = :version
            WHERE q.questionId = :id AND q.scoringVersion = :version
              AND (q.aiExplanation IS NULL OR q.aiExplanation = ''
                   OR (q.aiExplanationSource = 'AI' AND (q.aiExplanationVersion IS NULL OR q.aiExplanationVersion <> :version)))""")
    int cacheAiExplanation(@Param("id") Long id, @Param("version") Integer version, @Param("text") String text);

    /**
     * PQ-01 candidate questions: moved from the deleted PracticeExamRepository.
     * Active, approved, not deleted, not inside a passage group, of the requested types,
     * in a visible module (or none). moduleIds is ignored when allModules is true.
     */
    @Query("SELECT new com.examprep.dto.student.QuestionCandidate(q.questionId, m.moduleId, m.title, q.difficulty, q.questionType, q.content) " +
            "FROM Question q LEFT JOIN q.module m " +
            "WHERE q.course.courseId = :courseId AND q.status = 'ACTIVE' AND q.approvalStatus = 'APPROVED' " +
            "AND q.deletedAt IS NULL AND q.sourceDocumentId IS NULL " +
            "AND NOT (COALESCE(q.source, '') = 'AI' AND COALESCE(q.creatorRole, '') = 'STUDENT') " +
            "AND q.group IS NULL AND q.questionType IN :types " +
            "AND (m IS NULL OR m.status <> 'HIDDEN') " +
            "AND (:allModules = true OR m.moduleId IN :moduleIds) " +
            "AND (:difficulty IS NULL OR q.difficulty = :difficulty)")
    List<com.examprep.dto.student.QuestionCandidate> findPracticeCandidates(@Param("courseId") Long courseId, @Param("types") Collection<String> types,
                                           @Param("allModules") boolean allModules, @Param("moduleIds") Collection<Long> moduleIds,
                                           @Param("difficulty") String difficulty);
}
