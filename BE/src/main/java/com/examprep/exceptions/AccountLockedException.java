package com.examprep.exceptions;

import com.examprep.dto.ResponseCode;
import lombok.Getter;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * Thrown when an account is temporarily locked after too many consecutive
 * failed sign-in attempts (HTTP 423 Locked).
 */
@Getter
public class AccountLockedException extends BaseException {

    private final Instant lockedUntil;
    private final long remainingSeconds;

    public AccountLockedException(Instant lockedUntil, Instant now) {
        this(lockedUntil, Math.max(1L, (long) Math.ceil(Duration.between(now, lockedUntil).toMillis() / 1000.0)));
    }

    private AccountLockedException(Instant lockedUntil, long remainingSeconds) {
        super(
                ResponseCode.ACCOUNT_LOCKED,
                buildMessage(remainingSeconds),
                Map.of(
                        "code", ResponseCode.ACCOUNT_LOCKED.getCode(),
                        "lockedUntil", lockedUntil.toString(),
                        "remainingSeconds", remainingSeconds
                )
        );
        this.lockedUntil = lockedUntil;
        this.remainingSeconds = remainingSeconds;
    }

    private static String buildMessage(long remainingSeconds) {
        long minutes = Math.max(1L, (long) Math.ceil(remainingSeconds / 60.0));
        return "Your account is temporarily locked due to too many failed sign-in attempts. "
                + "Please try again in " + minutes + " minute(s) or contact your system administrator.";
    }
}
