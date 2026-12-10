import http from 'k6/http';
import { check, sleep } from 'k6';
import { BASE_URL, ensureStudentToken, authHeaders } from './common.js';

// TC-PERF-006: Spike Test (sudden jump 10 -> 200 VUs in 5s, hold 15s, ramp down)
// Purpose: Evaluate sudden traffic surge resilience & recovery time
export const options = {
  stages: [
    { duration: '5s', target: 10 },
    { duration: '5s', target: 200 },
    { duration: '15s', target: 200 },
    { duration: '5s', target: 10 },
  ],
  thresholds: {
    http_req_duration: ['p(95)<=3000'],
    http_req_failed: ['rate<0.05'],
  },
};

export function setup() {
  return {
    studentToken: ensureStudentToken(),
  };
}

export default function (data) {
  const hdrs = authHeaders(data.studentToken);
  const r1 = http.get(`${BASE_URL}/api/v1/dashboard/student`, hdrs);
  check(r1, { 'spike dashboard 200': (r) => r.status === 200 });

  const r2 = http.get(`${BASE_URL}/api/v1/student/courses?page=0&size=12`, hdrs);
  check(r2, { 'spike courses 200': (r) => r.status === 200 });

  sleep(0.3);
}
