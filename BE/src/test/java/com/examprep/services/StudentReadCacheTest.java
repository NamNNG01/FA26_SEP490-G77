package com.examprep.services;

import com.examprep.dto.StudentDashboardResponse;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StudentReadCacheTest {
    private final DriverManagerDataSource dataSource = spy(new DriverManagerDataSource("jdbc:h2:mem:student_reads"));
    private final DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
    private final StudentReadCache cache = new StudentReadCache(transactions, 30_000);

    @Test
    void hitsOnAllThreeViewsBorrowNoConnectionsAndPagesAreScoped() throws SQLException {
        var page = PageRequest.of(0, 12);
        var dashboard = StudentDashboardResponse.builder().build();
        cache.dashboard(1L, () -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            assertTrue(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
            return dashboard;
        });
        cache.courses(1L, null, null, page, () -> Page.empty(page));
        cache.exams(1L, page, () -> Page.empty(page));
        verify(dataSource, times(3)).getConnection();

        assertSame(dashboard, cache.dashboard(1L, () -> fail("dashboard cache miss")));
        cache.courses(1L, null, null, PageRequest.of(0, 12), () -> fail("course cache miss"));
        cache.exams(1L, page, () -> fail("exam cache miss"));
        verify(dataSource, times(3)).getConnection();

        cache.courses(2L, null, null, page, Page::empty);
        cache.courses(1L, 2L, null, page, Page::empty);
        cache.courses(1L, null, "%java%", page, Page::empty);
        cache.exams(1L, page.next(), Page::empty);
        cache.exams(2L, page, Page::empty);
        verify(dataSource, times(8)).getConnection();
    }

    @Test
    void suspendsOuterWritesForCachedReadsAndPreservesThemWhenCachingIsDisabled() {
        var disabled = new StudentReadCache(transactions, 0);
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            Object outer = TransactionSynchronizationManager.getResource(dataSource);
            assertNotNull(outer);
            cache.dashboard(1L, () -> {
                assertNotSame(outer, TransactionSynchronizationManager.getResource(dataSource));
                assertTrue(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
                return StudentDashboardResponse.builder().build();
            });
            assertSame(outer, TransactionSynchronizationManager.getResource(dataSource));
            disabled.dashboard(1L, () -> {
                assertSame(outer, TransactionSynchronizationManager.getResource(dataSource));
                return StudentDashboardResponse.builder().build();
            });
        });
    }
}
