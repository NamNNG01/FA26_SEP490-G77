package com.examprep.services;

import com.examprep.exceptions.AccountLockedException;
import com.examprep.exceptions.BadRequestException;
import com.examprep.exceptions.ResourceNotFoundException;
import com.examprep.exceptions.UnauthorizedException;
import com.examprep.dto.*;
import com.examprep.entities.PasswordResetToken;
import com.examprep.repositories.PasswordResetTokenRepository;
import com.examprep.entities.RefreshToken;
import com.examprep.repositories.RefreshTokenRepository;
import com.examprep.entities.User;
import com.examprep.repositories.UserRepository;
import com.examprep.security.AuthUserCache;
import com.examprep.security.GoogleTokenVerifier;
import com.examprep.security.GoogleUserInfo;
import com.examprep.security.JwtTokenProvider;
import com.examprep.security.UserPrincipal;
import com.examprep.util.validation.ValidPasswordValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordResetTokenRepository passwordResetTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider tokenProvider;
    private final PasswordResetMailService mailService;
    private final GoogleTokenVerifier googleTokenVerifier;
    private AuthUserCache authUserCache;

    @Autowired(required = false)
    void setAuthUserCache(AuthUserCache authUserCache) {
        this.authUserCache = authUserCache;
    }

    private void evictAuthCache(Long userId) {
        if (authUserCache != null) {
            authUserCache.evict(userId);
        }
    }

    @Value("${app.frontend.base-url:https://almostgone.vn}")
    private String frontendBaseUrl;

    @Value("${app.frontend.password-reset-path:/reset-password}")
    private String passwordResetPath;

    @Value("${app.mail.forgot-cooldown-ms:30000}")
    private long forgotCooldownMs = 30000;

    @Value("${app.auth.max-failed-attempts:5}")
    private int maxFailedAttempts = 5;

    @Value("${app.auth.lock-duration-minutes:15}")
    private long lockDurationMinutes = 15;

    private final Map<String, Long> forgotLastSentAt = new ConcurrentHashMap<>();
    private final ExecutorService resetMailExecutor = Executors.newFixedThreadPool(2, task -> {
        Thread thread = new Thread(task, "reset-mail");
        thread.setDaemon(true);
        return thread;
    });

    @PreDestroy
    void shutdownMailExecutor() {
        resetMailExecutor.shutdown();
    }

    public static final long RESET_TOKEN_EXPIRATION_MS = 15 * 60 * 1000L;
    public static final long RESET_TOKEN_EXPIRATION_MINUTES = RESET_TOKEN_EXPIRATION_MS / 60000L;

    // Column widths the Google profile data has to fit into (V1 + V4 migrations).
    static final int USER_EMAIL_MAX_LENGTH = 150;
    static final int USER_FULL_NAME_MAX_LENGTH = 100;
    static final int USER_AVATAR_URL_MAX_LENGTH = 512;

    @Override
    @Transactional
    public UserResponse register(RegisterRequest request) {
        String email = normalizeEmail(request.getEmail());
        log.info("Registering new user account");

        if (userRepository.existsByEmail(email)) {
            throw new BadRequestException("Email is already registered.");
        }

        String password = request.getPassword();
        validatePasswordPolicy(password);

        // Always assign STUDENT role for registration (role stored directly on users.role_name)
        User user = User.builder()
                .email(email)
                .passwordHash(passwordEncoder.encode(password))
                .fullName(request.getFullName().trim())
                .roleName(User.ROLE_STUDENT)
                .status(User.STATUS_ACTIVE)
                .build();

        User savedUser = userRepository.save(user);
        log.info("User registered successfully with ID: {}", savedUser.getUserId());
        return UserResponse.from(savedUser);
    }

    @Override
    @Transactional(noRollbackFor = {UnauthorizedException.class, AccountLockedException.class})
    public LoginResponse login(LoginRequest request) {
        String email = normalizeEmail(request.getEmail());
        User user = userRepository.findByEmailForUpdate(email)
                .orElseThrow(() -> new UnauthorizedException("Invalid email or password."));

        if (!User.STATUS_ACTIVE.equalsIgnoreCase(user.getStatus())) {
            throw new UnauthorizedException(
                    "User account is inactive or blocked.");
        }

        Instant now = Instant.now();
        if (isAccountLocked(user, now)) {
            throw new AccountLockedException(user.getLockedUntil(), now);
        }

        if (user.getLockedUntil() != null) {
            clearLockout(user);
        }

        boolean passwordMatches =
                user.getPasswordHash() != null && passwordEncoder.matches(
                        request.getPassword(),
                        user.getPasswordHash());

        if (!passwordMatches) {
            int maxAttempts = Math.max(1, maxFailedAttempts);
            long lockMinutes = Math.max(1L, lockDurationMinutes);
            int attempts = (user.getFailedLoginAttempts() == null ? 0 : user.getFailedLoginAttempts()) + 1;
            user.setFailedLoginAttempts(attempts);
            if (attempts >= maxAttempts) {
                Instant lockedUntil = now.plus(lockMinutes, ChronoUnit.MINUTES);
                user.setLockedUntil(lockedUntil);
                userRepository.save(user);
                log.warn("User ID {} locked until {} after {} failed login attempts.",
                        user.getUserId(), lockedUntil, attempts);
                throw new AccountLockedException(lockedUntil, now);
            }
            userRepository.save(user);
            throw new UnauthorizedException("Invalid email or password.");
        }

        clearLockout(user);
        // UM-01..05: surface "Last Login" in the admin user screens.
        user.setLastLoginAt(now);
        userRepository.save(user);

        LoginResponse session = issueSession(user);
        log.info("User ID {} logged in successfully.", user.getUserId());
        return session;
    }

    @Override
    @Transactional(noRollbackFor = {UnauthorizedException.class, AccountLockedException.class})
    public GoogleLoginResponse loginWithGoogle(GoogleLoginRequest request) {
        log.info("Processing Google Sign-In");

        // Only claims that survived signature/audience/issuer/expiry checks — see
        // GoogleTokenVerifier. Everything below works off these, never the raw token.
        GoogleUserInfo googleUser = googleTokenVerifier.verify(request.getIdToken());
        String email = normalizeEmail(googleUser.email());

        if (email == null || email.isEmpty()) {
            throw new UnauthorizedException("The Google account does not expose an email address.");
        }
        if (email.length() > USER_EMAIL_MAX_LENGTH) {
            throw new BadRequestException("Email must not exceed 150 characters.");
        }
        // Linking an account by email is only safe for an address Google has
        // verified; otherwise a Google account could claim someone else's row.
        if (!googleUser.emailVerified()) {
            throw new UnauthorizedException("The Google account email address has not been verified.");
        }

        boolean newUser = false;
        User user = userRepository.findByGoogleId(googleUser.googleId()).orElse(null);

        if (user == null) {
            user = userRepository.findByEmail(email).orElse(null);
        }

        Instant now = Instant.now();
        if (user == null) {
            user = User.builder()
                    .email(email)
                    .fullName(resolveFullName(googleUser, email))
                    .avatarUrl(safeAvatarUrl(googleUser.avatarUrl()))
                    .googleId(googleUser.googleId())
                    .roleName(User.ROLE_STUDENT)
                    .status(User.STATUS_ACTIVE)
                    .build();
            newUser = true;
            log.info("Provisioning a new STUDENT account from Google Sign-In");
        } else {
            if (!User.STATUS_ACTIVE.equalsIgnoreCase(user.getStatus())) {
                throw new UnauthorizedException("User account is inactive or blocked.");
            }
            if (isAccountLocked(user, now)) {
                throw new AccountLockedException(user.getLockedUntil(), now);
            }
            if (user.getGoogleId() != null && !user.getGoogleId().equals(googleUser.googleId())) {
                log.warn("Google Sign-In refused for user ID {}: another Google account already owns this email",
                        user.getUserId());
                throw new UnauthorizedException("This email address is linked to a different Google account.");
            }
            // Linking an unverified password-only account by verified Google email must revoke
            // any pre-existing password/session so a pre-registrant cannot retain account access.
            if (user.getGoogleId() == null) {
                user.setGoogleId(googleUser.googleId());
                user.setPasswordHash(null);
                user.setPasswordChangedAt(now);
                refreshTokenRepository.revokeAllByUserId(user.getUserId(), now);
                evictAuthCache(user.getUserId());
            }
            if (user.getAvatarUrl() == null || user.getAvatarUrl().isBlank()) {
                user.setAvatarUrl(safeAvatarUrl(googleUser.avatarUrl()));
            }
            clearLockout(user);
            log.info("Google Sign-In matched user ID {}", user.getUserId());
        }

        user.setLastLoginAt(now);
        User savedUser = userRepository.save(user);

        return GoogleLoginResponse.from(issueSession(savedUser), newUser);
    }

    /**
     * Mints the access/refresh pair shared by every successful sign-in
     * (AUTH-02 and AUTH-09). The caller owns the transaction and is
     * responsible for having refreshed {@code lastLoginAt} first.
     */
    private LoginResponse issueSession(User user) {
        String accessToken = tokenProvider.generateAccessToken(user);
        String rawRefreshToken = tokenProvider.generateRawRefreshToken();
        refreshTokenRepository.save(newRefreshToken(user, rawRefreshToken));

        return LoginResponse.builder()
                .accessToken(accessToken)
                .refreshToken(rawRefreshToken)
                .tokenType("Bearer")
                .expiresIn(JwtTokenProvider.ACCESS_TOKEN_EXPIRATION_MS / 1000)
                .user(UserResponse.from(user))
                .build();
    }

    @Override
    @Transactional
    public TokenResponse refreshToken(RefreshTokenRequest request) {
        log.info("Processing Refresh Token Rotation");

        RefreshToken refreshTokenEntity = refreshTokenRepository
                .findByTokenHash(tokenProvider.hashToken(request.getRefreshToken()))
                .orElseThrow(() -> new UnauthorizedException("Invalid refresh token."));

        if (refreshTokenEntity.getRevokedAt() != null) {
            log.warn("Attempted use of revoked refresh token for user ID: {}", refreshTokenEntity.getUser().getUserId());
            refreshTokenRepository.revokeAllByUserId(refreshTokenEntity.getUser().getUserId(), Instant.now());
            throw new UnauthorizedException("Refresh token has been revoked.");
        }

        if (refreshTokenEntity.getExpiresAt().isBefore(Instant.now())) {
            log.warn("Expired refresh token for user ID: {}", refreshTokenEntity.getUser().getUserId());
            throw new UnauthorizedException("Refresh token has expired.");
        }

        User user = refreshTokenEntity.getUser();
        if (!User.STATUS_ACTIVE.equalsIgnoreCase(user.getStatus())) {
            throw new UnauthorizedException("User account is no longer active.");
        }

        int revoked = refreshTokenRepository.revokeIfActive(refreshTokenEntity.getRefreshTokenId(), Instant.now());
        if (revoked == 0) {
            refreshTokenRepository.revokeAllByUserId(user.getUserId(), Instant.now());
            throw new UnauthorizedException("Refresh token has already been used.");
        }

        String newAccessToken = tokenProvider.generateAccessToken(user);
        String newRawRefreshToken = tokenProvider.generateRawRefreshToken();
        refreshTokenRepository.save(newRefreshToken(user, newRawRefreshToken));

        log.info("Refresh Token Rotation completed for user ID: {}", user.getUserId());

        return TokenResponse.builder()
                .accessToken(newAccessToken)
                .refreshToken(newRawRefreshToken)
                .tokenType("Bearer")
                .expiresIn(JwtTokenProvider.ACCESS_TOKEN_EXPIRATION_MS / 1000)
                .build();
    }

    @Override
    @Transactional
    public void logout(LogoutRequest request, UserPrincipal currentUser) {
        log.info("Logging out single session for user ID: {}", currentUser.getId());

        String hashedInputToken = tokenProvider.hashToken(request.getRefreshToken());

        refreshTokenRepository.findByTokenHash(hashedInputToken)
                .ifPresent(token -> {
                    if (token.getUser().getUserId().equals(currentUser.getId()) && token.getRevokedAt() == null) {
                        token.setRevokedAt(Instant.now());
                        refreshTokenRepository.save(token);
                    }
                });
    }

    @Override
    @Transactional
    public void logoutAll(UserPrincipal currentUser) {
        log.info("Logging out ALL active sessions for user ID: {}", currentUser.getId());
        Instant now = Instant.now();
        refreshTokenRepository.revokeAllByUserId(currentUser.getId(), now);
        userRepository.findById(currentUser.getId()).ifPresent(user -> {
            user.setPasswordChangedAt(now);
            userRepository.save(user);
            evictAuthCache(user.getUserId());
        });
    }

    @Override
    @Transactional
    public void forgotPassword(ForgotPasswordRequest request) {
        String email = normalizeEmail(request.getEmail());
        log.info("Password reset requested");
        if (forgotCooldownMs > 0) {
            long nowMs = System.currentTimeMillis();
            Long last = forgotLastSentAt.get(email);
            if (last != null && nowMs - last < forgotCooldownMs) {
                return;
            }
            forgotLastSentAt.put(email, nowMs);
            if (forgotLastSentAt.size() > 10_000) {
                forgotLastSentAt.entrySet().removeIf(e -> nowMs - e.getValue() >= forgotCooldownMs);
            }
        }

        // Uniform response: never reveal whether the email exists.
        userRepository.findByEmail(email).ifPresent(this::sendPasswordResetEmail);
    }

    @Override
    @Transactional
    public void sendPasswordResetEmail(User user) {
        passwordResetTokenRepository.invalidateAllActiveByUserId(user.getUserId(), Instant.now());
        String rawToken = tokenProvider.generateRawRefreshToken();
        passwordResetTokenRepository.save(PasswordResetToken.builder()
                .user(user)
                .tokenHash(tokenProvider.hashToken(rawToken))
                .expiresAt(Instant.now().plusMillis(RESET_TOKEN_EXPIRATION_MS))
                .build());
        String resetLink = buildResetLink(rawToken);
        String targetEmail = user.getEmail();
        String targetName = user.getFullName();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    resetMailExecutor.execute(() -> deliverResetMail(targetEmail, targetName, resetLink));
                }
            });
        } else {
            deliverResetMail(targetEmail, targetName, resetLink);
        }
    }

    private void deliverResetMail(String email, String fullName, String resetLink) {
        boolean delivered = mailService.sendPasswordResetEmail(
                email, fullName, resetLink, RESET_TOKEN_EXPIRATION_MINUTES);
        if (delivered) {
            log.info("Password reset email sent");
        } else {
            log.warn("Password reset token issued but email delivery is disabled or failed. "
                    + "Set MAIL_ENABLED=true with a Gmail App Password to deliver reset emails.");
        }
    }

    private String buildResetLink(String rawToken) {
        String base = frontendBaseUrl != null ? frontendBaseUrl.replaceAll("/+$", "") : "";
        String path = passwordResetPath != null ? passwordResetPath : "/reset-password";
        if (!path.startsWith("/")) {
            path = "/" + path;
        }
        return base + path + "?token=" + rawToken;
    }

    @Override
    @Transactional
    public void resetPassword(ResetPasswordRequest request) {
        log.info("Processing password reset");

        PasswordResetToken resetToken = passwordResetTokenRepository
                .findByTokenHash(tokenProvider.hashToken(request.getToken()))
                .orElseThrow(() -> new UnauthorizedException("Invalid or expired reset token."));

        if (resetToken.getUsedAt() != null) {
            log.warn("Attempted use of already-used reset token");
            throw new UnauthorizedException("Invalid or expired reset token.");
        }

        if (resetToken.getExpiresAt().isBefore(Instant.now())) {
            log.warn("Expired reset token used");
            throw new UnauthorizedException("Invalid or expired reset token.");
        }

        User user = resetToken.getUser();
        if (!User.STATUS_ACTIVE.equalsIgnoreCase(user.getStatus())) {
            throw new UnauthorizedException("User account is no longer active.");
        }

        if (user.getPasswordHash() != null && passwordEncoder.matches(request.getNewPassword(), user.getPasswordHash())) {
            throw new BadRequestException("New password must be different from the current password.");
        }
        validatePasswordPolicy(request.getNewPassword());

        int marked = passwordResetTokenRepository.markAsUsed(resetToken.getResetTokenId(), Instant.now());
        if (marked == 0) {
            throw new UnauthorizedException("Invalid or expired reset token.");
        }

        Instant now = Instant.now();
        user.setPasswordHash(passwordEncoder.encode(request.getNewPassword()));
        user.setPasswordChangedAt(now);
        clearLockout(user);
        userRepository.save(user);
        refreshTokenRepository.revokeAllByUserId(user.getUserId(), now);
        passwordResetTokenRepository.invalidateAllActiveByUserId(user.getUserId(), now);
        evictAuthCache(user.getUserId());

        log.info("Password reset successfully for user ID: {}", user.getUserId());
    }

    @Override
    @Transactional
    public void changePassword(ChangePasswordRequest request, UserPrincipal currentUser) {
        log.info("Changing password for user ID: {}", currentUser.getId());

        User user = userRepository.findById(currentUser.getId())
                .orElseThrow(() -> new ResourceNotFoundException("User not found."));

        if (!User.STATUS_ACTIVE.equalsIgnoreCase(user.getStatus())) {
            throw new UnauthorizedException("User account is no longer active.");
        }

        if (user.getPasswordHash() == null || !passwordEncoder.matches(request.getCurrentPassword(), user.getPasswordHash())) {
            throw new UnauthorizedException("Current password is incorrect.");
        }

        if (request.getCurrentPassword().equals(request.getNewPassword())
                || (user.getPasswordHash() != null && passwordEncoder.matches(request.getNewPassword(), user.getPasswordHash()))) {
            throw new BadRequestException("New password must be different from the current password.");
        }
        validatePasswordPolicy(request.getNewPassword());

        Instant now = Instant.now();
        user.setPasswordHash(passwordEncoder.encode(request.getNewPassword()));
        user.setPasswordChangedAt(now);
        clearLockout(user);
        userRepository.save(user);
        refreshTokenRepository.revokeAllByUserId(user.getUserId(), now);
        passwordResetTokenRepository.invalidateAllActiveByUserId(user.getUserId(), now);
        evictAuthCache(user.getUserId());

        log.info("Password changed successfully for user ID: {}", user.getUserId());
    }

    private static boolean isAccountLocked(User user, Instant now) {
        return user.getLockedUntil() != null && now.isBefore(user.getLockedUntil());
    }

    private static void clearLockout(User user) {
        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);
    }

    private void validatePasswordPolicy(String password) {
        ValidPasswordValidator.violation(password).ifPresent(msg -> {
            throw new BadRequestException(msg);
        });
    }

    private RefreshToken newRefreshToken(User user, String rawToken) {
        return RefreshToken.builder()
                .user(user)
                .tokenHash(tokenProvider.hashToken(rawToken))
                .expiresAt(Instant.now().plusMillis(JwtTokenProvider.REFRESH_TOKEN_EXPIRATION_MS))
                .build();
    }

    private static String normalizeEmail(String email) {
        return email == null ? null : email.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * A Google profile may omit the display name. Fall back to the local part of
     * the email, and keep the result inside {@code users.full_name}.
     */
    private static String resolveFullName(GoogleUserInfo googleUser, String email) {
        String name = googleUser.fullName();
        if (name == null || name.isBlank()) {
            int at = email.indexOf('@');
            name = at > 0 ? email.substring(0, at) : email;
        }
        name = name.trim();
        return name.length() > USER_FULL_NAME_MAX_LENGTH
                ? name.substring(0, USER_FULL_NAME_MAX_LENGTH)
                : name;
    }

    /**
     * A truncated URL points nowhere, so an over-long picture is dropped rather
     * than stored broken. It is display data only — the avatar can stay empty.
     */
    private static String safeAvatarUrl(String avatarUrl) {
        if (avatarUrl == null) {
            return null;
        }
        String trimmed = avatarUrl.trim();
        if (trimmed.isEmpty() || trimmed.length() > USER_AVATAR_URL_MAX_LENGTH) {
            return null;
        }
        return trimmed;
    }
}
