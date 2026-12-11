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
    private final long ttlMillis;
    private final ShortTtlCache<Long, CachedAuthUser> cache;

    public AuthUserCache(
            UserRepository userRepository,
            @Value("${app.auth-cache.ttl-ms:30000}") long ttlMillis) {
        this.userRepository = userRepository;
        this.ttlMillis = ttlMillis;
        this.cache = new ShortTtlCache<>(ttlMillis, 4096);
    }

    public CachedAuthUser get(Long userId) {
        if (userId == null) {
            return null;
        }
        if (ttlMillis <= 0) {
            return userRepository.findAuthUserById(userId).orElse(null);
        }
        CachedAuthUser user = cache.getOrCompute(userId, () -> userRepository.findAuthUserById(userId).orElse(null));
        if (user == null) {
            // Never retain negative misses so newly registered users authenticate immediately.
            cache.evict(userId);
        }
        return user;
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
