package com.examprep.services;

import com.examprep.dto.StudentDashboardResponse;
import com.examprep.dto.student.CourseCardDto;
import com.examprep.dto.student.MyExamDto;
import com.examprep.util.ShortTtlCache;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.function.Supplier;

/** Only the thread loading a missing student view opens a read transaction. */
@Component
public class StudentReadCache {
    private record CoursePage(Long userId, Long categoryId, String search, Pageable page) {}
    private record ExamPage(Long userId, Pageable page) {}

    private final ShortTtlCache<Long, StudentDashboardResponse> dashboards;
    private final ShortTtlCache<CoursePage, Page<CourseCardDto>> courses;
    private final ShortTtlCache<ExamPage, Page<MyExamDto>> exams;
    private final TransactionTemplate readOnly;
    private final TransactionTemplate outsideTransaction;
    private final boolean enabled;

    public StudentReadCache(PlatformTransactionManager transactions,
                            @Value("${app.read-cache.ttl-ms:5000}") long ttlMillis) {
        dashboards = new ShortTtlCache<>(ttlMillis, 512);
        courses = new ShortTtlCache<>(ttlMillis, 512);
        exams = new ShortTtlCache<>(ttlMillis, 512);
        enabled = ttlMillis > 0;
        readOnly = new TransactionTemplate(transactions);
        readOnly.setReadOnly(true);
        outsideTransaction = new TransactionTemplate(transactions);
        outsideTransaction.setPropagationBehavior(Propagation.NOT_SUPPORTED.value());
    }

    public StudentDashboardResponse dashboard(Long userId, Supplier<StudentDashboardResponse> loader) {
        return read(dashboards, userId, loader);
    }

    public Page<CourseCardDto> courses(Long userId, Long categoryId, String search, Pageable page,
                                       Supplier<Page<CourseCardDto>> loader) {
        return read(courses, new CoursePage(userId, categoryId, search, page), loader);
    }

    public Page<MyExamDto> exams(Long userId, Pageable page, Supplier<Page<MyExamDto>> loader) {
        return read(exams, new ExamPage(userId, page), loader);
    }

    private <K, V> V read(ShortTtlCache<K, V> cache, K key, Supplier<V> loader) {
        Supplier<V> load = () -> readOnly.execute(status -> loader.get());
        // Never publish an outer transaction's uncommitted data. Disabled caches retain read-your-writes.
        if (enabled && TransactionSynchronizationManager.isActualTransactionActive()) {
            return outsideTransaction.execute(status -> cache.getOrCompute(key, load));
        }
        return cache.getOrCompute(key, load);
    }
}
