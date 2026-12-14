import http from 'k6/http';
import { check, sleep } from 'k6';
import { Trend } from 'k6/metrics';
import { BASE_URL, createStudentPool, authHeaders } from './common.js';

// TC-PERF-007 (NFR-PER-07): Stress Test (step ramp 100 -> 250 -> 400 -> 500 VUs)
// Uses 4 sequential scenarios + dedicated Trend metrics per VU tier so exact breaking-point
// p95 latency is directly measured at 100, 250, 400, and 500 VUs (no aggregate guesswork).
const POOL_SIZE = Number(__ENV.POOL_SIZE || 50);

const tier100 = new Trend('stage_100vu_ms', true);
const tier250 = new Trend('stage_250vu_ms', true);
const tier400 = new Trend('stage_400vu_ms', true);
const tier500 = new Trend('stage_500vu_ms', true);

export const options = {
  scenarios: {
    stage_100vu: {
      executor: 'constant-vus',
      vus: 100,
      duration: '15s',
      startTime: '0s',
      exec: 'run100',
      tags: { stage: '100vu' },
    },
    stage_250vu: {
      executor: 'constant-vus',
      vus: 250,
      duration: '15s',
      startTime: '16s',
      exec: 'run250',
      tags: { stage: '250vu' },
    },
    stage_400vu: {
      executor: 'constant-vus',
      vus: 400,
      duration: '15s',
      startTime: '32s',
      exec: 'run400',
      tags: { stage: '400vu' },
    },
    stage_500vu: {
      executor: 'constant-vus',
      vus: 500,
      duration: '15s',
      startTime: '48s',
      exec: 'run500',
      tags: { stage: '500vu' },
    },
  },
  thresholds: {
    http_req_duration: ['p(95)<=3000'],
    http_req_failed: ['rate<0.05'],
  },
  setupTimeout: '120s',
};

export function setup() {
  return {
    tokens: createStudentPool('stress', POOL_SIZE),
  };
}

function hitEndpoints(data, trend, stageTag) {
  const token = data.tokens[(__VU - 1) % data.tokens.length];
  const hdrs = { ...authHeaders(token), tags: { stage: stageTag } };

  const r1 = http.get(`${BASE_URL}/api/v1/dashboard/student`, hdrs);
  trend.add(r1.timings.duration);
  check(r1, { 'stress dashboard 200': (r) => r.status === 200 });

  const r2 = http.get(`${BASE_URL}/api/v1/student/courses?page=0&size=12`, hdrs);
  trend.add(r2.timings.duration);
  check(r2, { 'stress courses 200': (r) => r.status === 200 });

  sleep(0.2);
}

export function run100(data) { hitEndpoints(data, tier100, '100vu'); }
export function run250(data) { hitEndpoints(data, tier250, '250vu'); }
export function run400(data) { hitEndpoints(data, tier400, '400vu'); }
export function run500(data) { hitEndpoints(data, tier500, '500vu'); }
