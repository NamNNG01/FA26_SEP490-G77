package com.examprep.services;

import com.examprep.dto.attempt.Snapshots;
import com.examprep.repositories.UserRepository;
import com.examprep.security.AuthUserCache;
import com.examprep.security.CachedAuthUser;
import com.examprep.util.MicroBatchExecutor;
import com.examprep.util.ShortTtlCache;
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

    @Test
    void shortTtlCacheHandlesNullKeysConcurrencyAndCapacity() throws Exception {
        com.examprep.util.ShortTtlCache<String, String> cache = new com.examprep.util.ShortTtlCache<>(60_000L, 2);

        // Null keys bypass caching safely without ConcurrentHashMap NPE
        assertNull(cache.getIfPresent(null));
        assertEquals("null-val", cache.getOrCompute(null, () -> "null-val"));
        cache.evict(null);

        // Concurrent calls on the same key coalesce onto one loader invocation
        java.util.concurrent.atomic.AtomicInteger loads = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.CountDownLatch inLoader = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch releaseLoader = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Future<String> f1 = pool.submit(() -> cache.getOrCompute("same", () -> {
                loads.incrementAndGet();
                inLoader.countDown();
                try {
                    releaseLoader.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return "computed-value";
            }));
            inLoader.await();
            java.util.concurrent.Future<String> f2 = pool.submit(() -> cache.getOrCompute("same", () -> {
                loads.incrementAndGet();
                return "should-not-run";
            }));
            releaseLoader.countDown();
            assertEquals("computed-value", f1.get());
            assertEquals("computed-value", f2.get());
            assertEquals(1, loads.get());
        } finally {
            pool.shutdownNow();
        }

        // Bounded capacity evicts oldest entries when maxEntries (2) is exceeded
        cache.getOrCompute("k2", () -> "v2");
        cache.getOrCompute("k3", () -> "v3");
        assertNull(cache.getIfPresent("same"));
        assertEquals("v2", cache.getIfPresent("k2"));
        assertEquals("v3", cache.getIfPresent("k3"));
    }

    @Test
    void evictDuringLoadPreventsStaleRefillAndUnrelatedKeysDoNotWait() throws Exception {
        ShortTtlCache<Long, String> cache = new ShortTtlCache<>(30_000, 4);
        CountDownLatch started = new CountDownLatch(1);
        CompletableFuture<String> blocked = new CompletableFuture<>();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> old = pool.submit(() -> cache.getOrCompute(1L, () -> {
                started.countDown();
                return blocked.join();
            }));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            // The previous striped locks forced these two keys to share a loader lock.
            assertEquals("other", pool.submit(() -> cache.getOrCompute(257L, () -> "other"))
                    .get(5, TimeUnit.SECONDS));
            cache.evict(1L);
            assertEquals("current", cache.getOrCompute(1L, () -> "current"));
            blocked.complete("stale");
            assertEquals("stale", old.get(5, TimeUnit.SECONDS));
            assertEquals("current", cache.getIfPresent(1L));
        } finally {
            blocked.complete("stale");
            pool.shutdownNow();
        }
    }

    @Test
    void failuresAndExpiredValuesCanBeReloaded() throws Exception {
        ShortTtlCache<Long, String> cache = new ShortTtlCache<>(10, 4);
        assertThrows(IllegalArgumentException.class, () -> cache.getOrCompute(1L, () -> {
            throw new IllegalArgumentException("failed read");
        }));
        assertEquals("first", cache.getOrCompute(1L, () -> "first"));
        Thread.sleep(30);
        assertEquals("second", cache.getOrCompute(1L, () -> "second"));
    }
}
