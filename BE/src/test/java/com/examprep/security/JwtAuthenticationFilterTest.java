package com.examprep.security;

import com.examprep.entities.User;
import com.examprep.repositories.UserRepository;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class JwtAuthenticationFilterTest {
    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void authenticatesEachTokenFromOneProjectionUntilInvalidated() throws Exception {
        var users = mock(UserRepository.class);
        var tokens = mock(JwtTokenProvider.class);
        var cache = new AuthUserCache(users, 30_000);
        var filter = new JwtAuthenticationFilter(tokens, users);
        filter.setAuthUserCache(cache);
        var claims = mock(Claims.class);
        when(tokens.getClaimsFromToken("test-token")).thenReturn(claims);
        when(claims.getSubject()).thenReturn("7");
        when(claims.get("role", String.class)).thenReturn(User.ROLE_COURSE_MANAGER);
        when(claims.get("iat_ms", Long.class)).thenReturn(100L);
        CachedAuthUser active = new CachedAuthUser(7L, "student@example.test", User.ROLE_STUDENT,
                User.STATUS_ACTIVE, Instant.ofEpochMilli(99L));
        CachedAuthUser changed = new CachedAuthUser(7L, active.email(), active.roleName(),
                User.STATUS_ACTIVE, Instant.ofEpochMilli(101L));
        when(users.findAuthUserById(7L)).thenReturn(Optional.of(active)).thenReturn(Optional.of(changed));

        assertEquals("ROLE_STUDENT", authenticate(filter).getAuthorities().iterator().next().getAuthority());
        assertNotNull(authenticate(filter));
        verify(users).findAuthUserById(7L);
        cache.evict(7L);
        assertNull(authenticate(filter), "a password change must invalidate the earlier token");
        verify(users, times(2)).findAuthUserById(7L);
        verify(users, never()).findById(anyLong());
        verify(tokens, times(3)).getClaimsFromToken("test-token");
    }

    private Authentication authenticate(JwtAuthenticationFilter filter) throws Exception {
        SecurityContextHolder.clearContext();
        var request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer test-token");
        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
        return SecurityContextHolder.getContext().getAuthentication();
    }
}
