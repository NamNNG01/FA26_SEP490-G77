package com.examprep.services;

import com.examprep.dto.attempt.Snapshots;
import com.examprep.util.ShortTtlCache;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Map;

/**
 * Bounded cache of the immutable per-attempt question paper metadata needed to validate draft
 * saves without re-reading and re-parsing {@code display_snapshot} JSONB on every autosave.
 * Disabled when {@code ttl-ms <= 0}.
 */
@Component
public class AttemptPaperCache {

    public record CachedQuestion(
            Long questionId,
            String questionType,
            Snapshots.DisplayQuestion display,
            String defaultCodeLanguage
    ) {
    }

    public record PaperMeta(Map<Long, CachedQuestion> byQuestionId) {
    }

    private final long ttlMillis;
    private final ShortTtlCache<Long, PaperMeta> cache;

    public AttemptPaperCache(@Value("${app.attempt-paper-cache.ttl-ms:10800000}") long ttlMillis) {
        this.ttlMillis = ttlMillis;
        this.cache = new ShortTtlCache<>(ttlMillis, 8192);
    }

    public boolean isEnabled() {
        return ttlMillis > 0;
    }

    public PaperMeta get(Long attemptId) {
        return isEnabled() ? cache.getIfPresent(attemptId) : null;
    }

    public PaperMeta getOrLoad(Long attemptId, java.util.function.Supplier<PaperMeta> loader) {
        if (!isEnabled() || attemptId == null) {
            return loader.get();
        }
        return cache.getOrCompute(attemptId, loader);
    }

    public void putAfterCommit(Long attemptId, PaperMeta meta) {
        if (!isEnabled() || attemptId == null || meta == null) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    cache.evict(attemptId);
                    cache.getOrCompute(attemptId, () -> meta);
                }
            });
        } else {
            cache.evict(attemptId);
            cache.getOrCompute(attemptId, () -> meta);
        }
    }

    public void evict(Long attemptId) {
        if (attemptId == null) {
            return;
        }
        cache.evict(attemptId);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    cache.evict(attemptId);
                }
            });
        }
    }
}
