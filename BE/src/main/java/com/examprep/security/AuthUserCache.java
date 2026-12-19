package com.examprep.security;

import com.examprep.repositories.UserRepository;
import com.examprep.util.ShortTtlCache;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Short-lived in-memory cache of active user auth metadata so high-concurrency endpoints
 * avoid a per-request {@code SELECT * FROM users} round-trip. Disabled when {@code ttl-ms <= 0}.
 */
@Component
public class AuthUserCache {

    private final UserRepository userRepository;
    private final ShortTtlCache<Long, CachedAuthUser> cache;

    public AuthUserCache(
            UserRepository userRepository,
            @Value("${app.auth-cache.ttl-ms:30000}") long ttlMillis) {
        this.userRepository = userRepository;
        this.cache = new ShortTtlCache<>(ttlMillis, 4096);
    }

    public CachedAuthUser get(Long userId) {
        if (userId == null) {
            return null;
        }
        return cache.getOrCompute(userId, () -> userRepository.findAuthUserById(userId).orElse(null));
    }

    public void evict(Long userId) {
        if (userId == null) {
            return;
        }
        cache.evict(userId);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    cache.evict(userId);
                }
            });
        }
    }
}
