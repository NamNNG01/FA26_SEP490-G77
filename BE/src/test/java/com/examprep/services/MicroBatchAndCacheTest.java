package com.examprep.services;

import com.examprep.dto.attempt.Snapshots;
import com.examprep.repositories.UserRepository;
import com.examprep.security.AuthUserCache;
import com.examprep.security.CachedAuthUser;
import com.examprep.util.MicroBatchExecutor;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MicroBatchAndCacheTest {

    private record TestItem(long primary, long secondary, String payload, CompletableFuture<String> future)
            implements MicroBatchExecutor.Item<String> {
    }

    @Test
    void microBatchExecutorCoalescesConcurrentItemsAndSerializesDuplicateKeys() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicInteger batchCalls = new AtomicInteger();

        MicroBatchExecutor<TestItem, String> exec = new MicroBatchExecutor<>(
                16, 1, TestItem::primary, TestItem::secondary, batch -> {
            int call = batchCalls.incrementAndGet();
            Set<Long> primaries = batch.stream().map(TestItem::primary).collect(Collectors.toSet());
            Set<Long> secondaries = batch.stream().map(TestItem::secondary).collect(Collectors.toSet());
            assertEquals(batch.size(), primaries.size(), "duplicate primary keys in same batch");
            assertEquals(batch.size(), secondaries.size(), "duplicate secondary keys in same batch");
            if (call == 1) {
                firstStarted.countDown();
                try {
                    assertTrue(releaseFirst.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            for (TestItem item : batch) {
                if ("BOOM".equals(item.payload())) {
                    item.future().completeExceptionally(new IllegalStateException("isolated failure"));
                } else {
                    item.future().complete("ok:" + item.payload() + ":b" + call);
                }
            }
        });

        ExecutorService pool = Executors.newFixedThreadPool(5);
        try {
            Future<String> f1 = pool.submit(() -> exec.execute(new TestItem(1L, 100L, "first", new CompletableFuture<>())));
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS));

            // Queue distinct items plus one duplicate primary (2L) and one duplicate secondary (101L) and one failure.
            Future<String> f2 = pool.submit(() -> exec.execute(new TestItem(2L, 101L, "a", new CompletableFuture<>())));
            Future<String> f3 = pool.submit(() -> exec.execute(new TestItem(2L, 102L, "dupPrimary", new CompletableFuture<>())));
            Future<String> f4 = pool.submit(() -> exec.execute(new TestItem(3L, 101L, "dupSecondary", new CompletableFuture<>())));
            Future<String> f5 = pool.submit(() -> exec.execute(new TestItem(4L, 103L, "BOOM", new CompletableFuture<>())));

            // Wait briefly so f2..f5 enqueue before releasing batch 1
            Thread.sleep(60);
            releaseFirst.countDown();

            assertEquals("ok:first:b1", f1.get(5, TimeUnit.SECONDS));
            assertTrue(f2.get(5, TimeUnit.SECONDS).startsWith("ok:a:"));
            assertTrue(f3.get(5, TimeUnit.SECONDS).startsWith("ok:dupPrimary:"));
            assertTrue(f4.get(5, TimeUnit.SECONDS).startsWith("ok:dupSecondary:"));
            assertThrows(Exception.class, () -> f5.get(5, TimeUnit.SECONDS));
            assertTrue(batchCalls.get() >= 2 && batchCalls.get() <= 4);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void authUserCacheHitsWithinTtlEvictsAndNeverCachesNull() {
        UserRepository repo = Mockito.mock(UserRepository.class);
        CachedAuthUser alice = new CachedAuthUser(1L, "a@test.com", "STUDENT", "ACTIVE", Instant.now());
        when(repo.findAuthUserById(1L)).thenReturn(Optional.of(alice));
        when(repo.findAuthUserById(99L)).thenReturn(Optional.empty());

        AuthUserCache cache = new AuthUserCache(repo, 10_000L);
        assertEquals(alice, cache.get(1L));
        assertEquals(alice, cache.get(1L));
        verify(repo, times(1)).findAuthUserById(1L);

        cache.evict(1L);
        assertEquals(alice, cache.get(1L));
        verify(repo, times(2)).findAuthUserById(1L);

        assertNull(cache.get(99L));
        assertNull(cache.get(99L));
        verify(repo, times(2)).findAuthUserById(99L);

        AuthUserCache disabled = new AuthUserCache(repo, 0L);
        disabled.get(1L);
        disabled.get(1L);
        verify(repo, times(4)).findAuthUserById(1L);
    }

    @Test
    void attemptPaperCacheStoresAndEvictsCleanly() {
        AttemptPaperCache cache = new AttemptPaperCache(60_000L);
        AttemptPaperCache.PaperMeta meta = new AttemptPaperCache.PaperMeta(Map.of(
                10L, new AttemptPaperCache.CachedQuestion(
                        10L, "SINGLE_CHOICE",
                        new Snapshots.DisplayQuestion(10L, 1, "SINGLE_CHOICE", "Q", List.of(), null, null, null),
                        null)));
        cache.putAfterCommit(55L, meta);
        assertSame(meta, cache.get(55L));

        cache.evict(55L);
        assertNull(cache.get(55L));
    }
}
