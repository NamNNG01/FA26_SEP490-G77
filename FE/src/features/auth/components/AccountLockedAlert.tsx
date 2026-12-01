import { useEffect, useState } from "react";
import { useNavigate } from "react-router";
import { Alert } from "@/components/ui/Alert";
import { ROUTES } from "@/app/routes";
import { accountLockedUntil, formatCountdown, secondsUntil } from "@/utils/accountLock";

const normalizeEmail = (value: string) => value.trim().toLowerCase();

/**
 * Temporary lockout after too many failed sign-ins, as shown on the auth pages.
 * `email` is null when the lock came from Google sign-in, whose account the form does not know.
 */
type AccountLock = { email: string | null; until: number };

export function useAccountLock() {
  const [lock, setLock] = useState<AccountLock | null>(null);
  const [now, setNow] = useState(() => Date.now());

  const remainingSec = lock ? secondsUntil(lock.until, now) : 0;
  const locked = remainingSec > 0;

  // Tick from the end time rather than counting down, so a throttled background tab stays right.
  useEffect(() => {
    if (!lock) return;
    const id = window.setInterval(() => {
      const tick = Date.now();
      setNow(tick);
      if (tick >= lock.until) setLock(null);
    }, 1000);
    return () => window.clearInterval(id);
  }, [lock]);

  return {
    locked,
    remainingSec,
    /** Only a lock on the typed e-mail blocks the form; a Google lock may belong to another account. */
    blocksEmail: locked && lock?.email != null,
    /** Starts the countdown when `err` is the 423 ACCOUNT_LOCKED answer; false for any other error. */
    lockFrom(err: unknown, email: string | null): boolean {
      const until = accountLockedUntil(err);
      if (until == null) return false;
      setNow(Date.now());
      setLock({ email: email == null ? null : normalizeEmail(email), until });
      return true;
    },
    /** The lock belongs to one account: typing another e-mail lifts a form lock. */
    onEmailChange(value: string) {
      if (lock?.email != null && normalizeEmail(value) !== lock.email) setLock(null);
    },
    clear: () => setLock(null),
  };
}

/** Warning banner with the countdown and a shortcut to reset the password, which lifts the lock. */
export function AccountLockedAlert({
  remainingSec,
  email,
}: {
  remainingSec: number;
  /** Prefilled on the Forgot password page. */
  email: string;
}) {
  const navigate = useNavigate();
  return (
    <div aria-live="polite">
      <Alert
        type="warning"
        title="Account temporarily locked"
        message={`Too many failed sign-in attempts. Please try again in ${formatCountdown(remainingSec)}, reset your password to unlock it now, or contact your system administrator.`}
      />
      <button
        type="button"
        onClick={() => navigate(ROUTES.forgotPassword, { state: { email: email.trim() } })}
        className="mt-2 text-sm text-brand-ink hover:underline font-medium"
      >
        Reset password to unlock
      </button>
    </div>
  );
}
