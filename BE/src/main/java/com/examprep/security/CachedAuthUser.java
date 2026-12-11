package com.examprep.security;

import java.time.Instant;

/**
 * Lightweight projection of {@code users} for JWT request authentication.
 */
public record CachedAuthUser(
        Long userId,
        String email,
        String roleName,
        String status,
        Instant passwordChangedAt
) {
}
