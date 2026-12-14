import http from 'k6/http';
import { check, sleep } from 'k6';
import { BASE_URL, createStudentPool, authHeaders } from './common.js';

// TC-PERF-001 (NFR-PER-01): Student dashboard loading with 100 concurrent users
// Multi-user pool avoids single-token cache bias; ramping-vus includes warm-up + steady-state window.
// Target: <= 3 s at p95, error rate < 1%
const POOL_SIZE = Number(__ENV.POOL_SIZE || 50);

export const options = {
  scenarios: {
    dashboard_load: {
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
    http_req_duration: ['p(95)<=3000'],
    http_req_failed: ['rate<0.01'],
    checks: ['rate==1'],
  },
  setupTimeout: '120s',
};

export function setup() {
  return {
    tokens: createStudentPool('dash', POOL_SIZE),
  };
}

export default function (data) {
  const token = data.tokens[(__VU - 1) % data.tokens.length];
  const r1 = http.get(`${BASE_URL}/api/v1/dashboard/student`, authHeaders(token));
  check(r1, { 'student dashboard 200': (r) => r.status === 200 });
  sleep(0.5);
}
