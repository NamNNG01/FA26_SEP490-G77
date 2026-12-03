package com.examprep.controllers;

import com.examprep.entities.User;
import com.examprep.repositories.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies real transaction commit behavior across HTTP calls (no outer test transaction):
 * failed sign-in attempts and lockout timestamps must persist even though login() throws
 * UnauthorizedException (401) or AccountLockedException (423).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AccountLockoutIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private UserRepository userRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JdbcTemplate jdbcTemplate;

    private Long createdUserId;
    private Long createdAdminId;

    @AfterEach
    void cleanup() {
        for (Long id : new Long[]{createdUserId, createdAdminId}) {
            if (id != null) {
                jdbcTemplate.update("DELETE FROM refresh_tokens WHERE user_id = ?", id);
                jdbcTemplate.update("DELETE FROM password_reset_tokens WHERE user_id = ?", id);
                userRepository.deleteById(id);
            }
        }
        createdUserId = null;
        createdAdminId = null;
    }

    @Test
    void failedLoginsPersistAcrossRequestsLockOnFifthAndAdminUnlockRestoresAccess() throws Exception {
        String email = "lockout-" + UUID.randomUUID() + "@example.com";
        User target = userRepository.save(User.builder()
                .email(email)
                .fullName("Lockout User")
                .passwordHash(passwordEncoder.encode("Secret123!"))
                .roleName(User.ROLE_STUDENT)
                .status(User.STATUS_ACTIVE)
                .build());
        createdUserId = target.getUserId();

        User admin = userRepository.save(User.builder()
                .email("admin-" + UUID.randomUUID() + "@example.com")
                .fullName("Admin User")
                .passwordHash(passwordEncoder.encode("Secret123!"))
                .roleName(User.ROLE_ADMIN)
                .status(User.STATUS_ACTIVE)
                .build());
        createdAdminId = admin.getUserId();

        String wrongPayload = json.writeValueAsString(Map.of("email", email, "password", "WrongPass1!"));
        String rightPayload = json.writeValueAsString(Map.of("email", email, "password", "Secret123!"));

        for (int attempt = 1; attempt <= 4; attempt++) {
            mvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(wrongPayload))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.message").value("Invalid email or password."));

            User persisted = userRepository.findById(createdUserId).orElseThrow();
            assertEquals(attempt, persisted.getFailedLoginAttempts());
            assertNull(persisted.getLockedUntil());
        }

        // 5th wrong attempt triggers 423 and persists lockedUntil.
        mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(wrongPayload))
                .andExpect(status().isLocked())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.data.code").value("ACCOUNT_LOCKED"))
                .andExpect(jsonPath("$.data.lockedUntil").isNotEmpty())
                .andExpect(jsonPath("$.data.remainingSeconds").isNumber());

        User locked = userRepository.findById(createdUserId).orElseThrow();
        assertEquals(5, locked.getFailedLoginAttempts());
        assertNotNull(locked.getLockedUntil());

        // Even the right password is rejected with 423 while locked.
        mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rightPayload))
                .andExpect(status().isLocked())
                .andExpect(jsonPath("$.data.code").value("ACCOUNT_LOCKED"));

        // Admin unlocks the account -> user can immediately log in.
        mvc.perform(post("/api/v1/admin/users/" + createdUserId + "/unlock")
                        .with(user(com.examprep.security.UserPrincipal.create(admin))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.lockedUntil").doesNotExist());

        mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rightPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty());

        User unlocked = userRepository.findById(createdUserId).orElseThrow();
        assertEquals(0, unlocked.getFailedLoginAttempts());
        assertNull(unlocked.getLockedUntil());
    }

    @Test
    void expiredLockoutAllowsLoginAndResetsCounter() throws Exception {
        String email = "expired-" + UUID.randomUUID() + "@example.com";
        User target = userRepository.save(User.builder()
                .email(email)
                .fullName("Expired Lock User")
                .passwordHash(passwordEncoder.encode("Secret123!"))
                .roleName(User.ROLE_STUDENT)
                .status(User.STATUS_ACTIVE)
                .failedLoginAttempts(5)
                .lockedUntil(Instant.now().minusSeconds(10))
                .build());
        createdUserId = target.getUserId();

        mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", "Secret123!"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty());

        User updated = userRepository.findById(createdUserId).orElseThrow();
        assertEquals(0, updated.getFailedLoginAttempts());
        assertNull(updated.getLockedUntil());
    }
}
