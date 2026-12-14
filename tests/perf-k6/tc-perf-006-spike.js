import http from 'k6/http';
import { check, sleep } from 'k6';
import { BASE_URL, createStudentPool, authHeaders } from './common.js';

// TC-PERF-006 (NFR-PER-06): Spike Test (sudden jump 10 -> 200 VUs in 5s, hold 20s, recover to 10 VUs)
// Multi-user pool exercises ShortTtlCache & AuthUserCache across distinct userIds under surge.
// Target: <= 3 s at p95, error rate < 5%
const POOL_SIZE = Number(__ENV.POOL_SIZE || 50);

export const options = {
  stages: [
    { duration: '5s', target: 10 },
    { duration: '5s', target: 200 },
    { duration: '20s', target: 200 },
    { duration: '10s', target: 10 },
  ],
  thresholds: {
    http_req_duration: ['p(95)<=3000'],
    http_req_failed: ['rate<0.05'],
    checks: ['rate==1'],
  },
  setupTimeout: '120s',
};

export function setup() {
  return {
    tokens: createStudentPool('spike', POOL_SIZE),
  };
}

export default function (data) {
  const token = data.tokens[(__VU - 1) % data.tokens.length];
  const hdrs = authHeaders(token);
  const r1 = http.get(`${BASE_URL}/api/v1/dashboard/student`, hdrs);
  check(r1, { 'spike dashboard 200': (r) => r.status === 200 });

  const r2 = http.get(`${BASE_URL}/api/v1/student/courses?page=0&size=12`, hdrs);
  check(r2, { 'spike courses 200': (r) => r.status === 200 });

  sleep(0.3);
}
