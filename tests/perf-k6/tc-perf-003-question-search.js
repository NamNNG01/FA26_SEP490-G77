import http from 'k6/http';
import { check, sleep } from 'k6';
import { BASE_URL, login, authHeaders } from './common.js';

// TC-PERF-002 (NFR-PER-02): Search questions in the Question Bank (20 VUs)
// Uses the real `search` query parameter (backed by PostgreSQL pg_trgm GIN index idx_q_content_trgm).
// Target: <= 2 s at p95, error rate < 1%
export const options = {
  scenarios: {
    question_search: {
      executor: 'ramping-vus',
      startVUs: 5,
      stages: [
        { duration: '10s', target: 20 }, // warm-up
        { duration: '45s', target: 20 }, // steady-state
        { duration: '5s', target: 0 },   // ramp-down
      ],
    },
  },
  thresholds: {
    http_req_duration: ['p(95)<=2000'],
    http_req_failed: ['rate<0.01'],
    checks: ['rate==1'],
  },
};

const KEYWORDS = ['security', 'database', 'network', 'java', 'cloud', 'exam'];

export function setup() {
  const email = __ENV.MANAGER_EMAIL || 'manager.csd201@examprep.vn';
  const password = __ENV.TEST_PASSWORD || 'Password123!';
  const managerToken = login(email, password);
  if (!managerToken) {
    throw new Error(`Manager login failed for ${email}`);
  }
  return { managerToken };
}

export default function (data) {
  const kw = KEYWORDS[Math.floor(Math.random() * KEYWORDS.length)];
  const res = http.get(
    `${BASE_URL}/api/v1/manager/questions?search=${encodeURIComponent(kw)}&page=0&size=20`,
    authHeaders(data.managerToken)
  );
  check(res, {
    'question search 200': (r) => r.status === 200,
    'question search non-empty': (r) => {
      const content = r.json('data.content');
      return Array.isArray(content) && content.length > 0;
    },
  });
  sleep(0.3);
}
