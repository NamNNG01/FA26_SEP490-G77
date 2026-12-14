import http from 'k6/http';
import { check } from 'k6';

export const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';

export function login(email, password) {
  const res = http.post(
    `${BASE_URL}/api/v1/auth/login`,
    JSON.stringify({ email, password }),
    { headers: { 'Content-Type': 'application/json' } }
  );
  check(res, {
    'login status 200': (r) => r.status === 200,
  });
  const body = res.json();
  return body && body.data ? body.data.accessToken : '';
}

export function ensureStudentToken() {
  if (__ENV.STUDENT_EMAIL && __ENV.TEST_PASSWORD) {
    return login(__ENV.STUDENT_EMAIL, __ENV.TEST_PASSWORD);
  }
  const email = `k6_perf_${Date.now()}@example.test`;
  const password = 'Password123!';
  http.post(
    `${BASE_URL}/api/v1/auth/register`,
    JSON.stringify({ email, password, fullName: 'K6 Perf Student' }),
    { headers: { 'Content-Type': 'application/json' } }
  );
  return login(email, password);
}

/**
 * Registers and authenticates a pool of distinct synthetic students (`k6_<prefix>_*@example.test`)
 * so AuthUserCache and ShortTtlCache are exercised realistically across multiple userIds
 * instead of hitting a single cached token 100% of the time.
 * All accounts created here match `k6_%@example.test` for deterministic post-test cleanup.
 */
export function createStudentPool(prefix, count) {
  const ts = Date.now();
  const pw = 'Password123!';
  const jsonHdr = { headers: { 'Content-Type': 'application/json' } };
  const regReqs = [];
  const loginReqs = [];
  for (let i = 0; i < count; i++) {
    const email = `k6_${prefix}_${ts}_${i}@example.test`;
    regReqs.push([
      'POST',
      `${BASE_URL}/api/v1/auth/register`,
      JSON.stringify({ email, password: pw, fullName: `K6 ${prefix} ${i}` }),
      jsonHdr,
    ]);
    loginReqs.push([
      'POST',
      `${BASE_URL}/api/v1/auth/login`,
      JSON.stringify({ email, password: pw }),
      jsonHdr,
    ]);
  }
  for (let off = 0; off < count; off += 25) {
    http.batch(regReqs.slice(off, off + 25));
  }
  const tokens = [];
  for (let off = 0; off < count; off += 25) {
    const resps = http.batch(loginReqs.slice(off, off + 25));
    for (const r of resps) {
      const tok = r.json()?.data?.accessToken || '';
      if (tok) tokens.push(tok);
    }
  }
  if (tokens.length < count) {
    throw new Error(`createStudentPool(${prefix}): expected ${count} tokens, got ${tokens.length}`);
  }
  return tokens;
}

export function authHeaders(token) {
  return {
    headers: {
      Authorization: `Bearer ${token}`,
      'Content-Type': 'application/json',
    },
  };
}
