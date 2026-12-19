package com.examprep.util;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Lightweight bounded short-TTL in-memory cache for read-heavy endpoints.
 * When ttlMillis <= 0, caching is bypassed completely.
 */
public class ShortTtlCache<K, V> {

    private record Entry<V>(V value, long writtenAt) { }

    // The monitor only guards metadata. Loaders and waiters for different keys run independently.
    private final Map<K, Entry<V>> store = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<K, CompletableFuture<V>> loading = new HashMap<>();
    private final long ttlNanos;
    private final int maxEntries;

    public ShortTtlCache(long ttlMillis, int maxEntries) {
        this.ttlNanos = TimeUnit.MILLISECONDS.toNanos(ttlMillis);
        this.maxEntries = Math.max(1, maxEntries);
    }

    public V getOrCompute(K key, Supplier<V> loader) {
        if (ttlNanos <= 0 || key == null) {
            return loader.get();
        }
        CompletableFuture<V> pending;
        boolean leader;
        synchronized (this) {
            V cached = getIfPresent(key);
            if (cached != null) return cached;
            pending = loading.get(key);
            leader = pending == null;
            if (leader) {
                pending = new CompletableFuture<>();
                loading.put(key, pending);
            }
        }
        if (!leader) {
            try {
                return pending.join();
            } catch (CompletionException ex) {
                if (ex.getCause() instanceof RuntimeException cause) throw cause;
                if (ex.getCause() instanceof Error cause) throw cause;
                throw ex;
            }
        }
        try {
            V fresh = loader.get();
            synchronized (this) {
                // An eviction during the load invalidates this result, even if a new load has started.
                if (loading.remove(key, pending) && fresh != null) {
                    if (store.size() >= maxEntries) {
                        store.remove(store.keySet().iterator().next());
                    }
                    store.put(key, new Entry<>(fresh, System.nanoTime()));
                }
            }
            pending.complete(fresh);
            return fresh;
        } catch (RuntimeException | Error ex) {
            synchronized (this) {
                loading.remove(key, pending);
            }
            pending.completeExceptionally(ex);
            throw ex;
        }
    }

    public synchronized V getIfPresent(K key) {
        Entry<V> cached = store.get(key);
        if (cached == null) return null;
        if (System.nanoTime() - cached.writtenAt() >= ttlNanos) {
            store.remove(key);
            return null;
        }
        return cached.value();
    }

    public synchronized void evict(K key) {
        store.remove(key);
        loading.remove(key);
    }

    public synchronized void clear() {
        store.clear();
        loading.clear();
    }
}
