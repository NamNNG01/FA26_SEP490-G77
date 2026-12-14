import http from 'k6/http';
import { check, sleep } from 'k6';
import { BASE_URL, createStudentPool, authHeaders } from './common.js';

// TC-PERF-003 (NFR-PER-03): Course list and exam list paging (100 concurrent users)
// Multi-user pool exercises ShortTtlCache & AuthUserCache across distinct userIds.
// Target: <= 2 s at p95, error rate < 1%
const POOL_SIZE = Number(__ENV.POOL_SIZE || 50);

export const options = {
  scenarios: {
    paging_load: {
      executor: 'ramping-vus',
      startVUs: 10,
      stages: [
        { duration: '10s', target: 100 }, // warm-up
        { duration: '45s', target: 100 }, // steady-state
        { duration: '5s', target: 0 },    // ramp-down
      ],
    },
  },
  thresholds: {
    http_req_duration: ['p(95)<=2000'],
    http_req_failed: ['rate<0.01'],
    checks: ['rate==1'],
  },
  setupTimeout: '120s',
};

export function setup() {
  return {
    tokens: createStudentPool('page', POOL_SIZE),
  };
}

export default function (data) {
  const page = __ITER % 3;
  const token = data.tokens[(__VU - 1) % data.tokens.length];
  const headers = authHeaders(token);

  const cRes = http.get(`${BASE_URL}/api/v1/student/courses?page=${page}&size=12`, headers);
  check(cRes, { 'courses paging 200': (r) => r.status === 200 });

  const eRes = http.get(`${BASE_URL}/api/v1/student/my-exams?page=${page}&size=12`, headers);
  check(eRes, { 'exams paging 200': (r) => r.status === 200 });

  sleep(0.3);
}
