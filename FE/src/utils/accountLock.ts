/**
 * Temporary account lockout after too many failed sign-ins.
 *
 * POST /auth/login answers 423 Locked with
 *   { success: false, message, data: { code: "ACCOUNT_LOCKED", lockedUntil, remainingSeconds } }
 * The lock is lifted when the time runs out, the user resets the password,
 * or a System Admin unlocks the account.
 */

export const ACCOUNT_LOCKED_CODE = "ACCOUNT_LOCKED";

type LockErrorShape = {
  response?: {
    status?: number;
    data?: { data?: { code?: unknown; lockedUntil?: unknown; remainingSeconds?: unknown } };
  };
};

/**
 * When `error` is the login's ACCOUNT_LOCKED answer, the epoch ms the lock ends at; else null.
 * `remainingSeconds` wins over `lockedUntil` so a wrong device clock does not skew the countdown.
 */
export function accountLockedUntil(error: unknown, now = Date.now()): number | null {
  const response = (error as LockErrorShape | null)?.response;
  const data = response?.data?.data;
  if (response?.status !== 423 && data?.code !== ACCOUNT_LOCKED_CODE) return null;

  if (typeof data?.remainingSeconds === "number" && data.remainingSeconds > 0) {
    return now + data.remainingSeconds * 1000;
  }
  const until = typeof data?.lockedUntil === "string" ? Date.parse(data.lockedUntil) : NaN;
  // Locked but no usable time: still block, but let the user retry after a minute.
  return Number.isNaN(until) ? now + 60_000 : until;
}

/** Whole seconds left until `untilMs`, never negative. */
export function secondsUntil(untilMs: number, now = Date.now()): number {
  return Math.max(0, Math.ceil((untilMs - now) / 1000));
}

/** 895 → "14:55"; an hour or more → "1:02:05". */
export function formatCountdown(totalSeconds: number): string {
  const s = Math.max(0, Math.floor(totalSeconds));
  const hours = Math.floor(s / 3600);
  const mm = String(Math.floor((s % 3600) / 60)).padStart(2, "0");
  const ss = String(s % 60).padStart(2, "0");
  return hours > 0 ? `${hours}:${mm}:${ss}` : `${mm}:${ss}`;
}

/** When a lockout ends, in the viewer's locale, e.g. "Dec 1, 2026, 10:25 AM". */
export function formatLockEnd(lockedUntil: string): string {
  return new Date(lockedUntil).toLocaleString(undefined, {
    dateStyle: "medium",
    timeStyle: "short",
  });
}

/** True while an admin-side `lockedUntil` (ISO instant) is still in the future. */
export function isTemporarilyLocked(lockedUntil: string | null | undefined, now = Date.now()) {
  if (!lockedUntil) return false;
  const until = Date.parse(lockedUntil);
  return !Number.isNaN(until) && until > now;
}
