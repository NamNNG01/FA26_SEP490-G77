import http from 'k6/http';
import { check, sleep } from 'k6';
import { BASE_URL, ensureStudentToken, authHeaders } from './common.js';

// TC-PERF-007: Stress Test (step ramp 100 -> 250 -> 400 -> 500 VUs)
// Purpose: Find system saturation / breaking point beyond 100-VU design target
export const options = {
  stages: [
    { duration: '15s', target: 100 },
    { duration: '15s', target: 250 },
    { duration: '15s', target: 400 },
    { duration: '15s', target: 500 },
    { duration: '5s', target: 0 },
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
  check(r1, { 'stress dashboard 200': (r) => r.status === 200 });

  const r2 = http.get(`${BASE_URL}/api/v1/student/courses?page=0&size=12`, hdrs);
  check(r2, { 'stress courses 200': (r) => r.status === 200 });

  sleep(0.2);
}
