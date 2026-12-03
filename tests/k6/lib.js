// Shared set-up for the load tests (Day 53): the same warm-up, load and report for every endpoint.
//
//   BASE_URL  AgentPass's public address (default http://localhost:8080)
//   RATE      requests per second to send during the measurement (default 3000, the NFR target)
//   DURATION  how long to measure (default 60s), after a 30-second warm-up that is not counted
//
// The load is an open model (constant-arrival-rate): k6 starts RATE requests per second whether or not the server
// keeps up, so a slow server shows up as high latency and "dropped_iterations", not as a quietly lower rate.
import { textSummary } from 'https://jslib.k6.io/k6-summary/0.1.0/index.js';

export const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const RATE = Number(__ENV.RATE || 3000);
const DURATION = __ENV.DURATION || '60s';

export function loadOptions() {
  return {
    discardResponseBodies: false,
    scenarios: {
      warmup: {
        executor: 'constant-arrival-rate',
        rate: Math.min(RATE, 500), timeUnit: '1s', duration: '30s',
        preAllocatedVUs: 50, maxVUs: 500,
        tags: { phase: 'warmup' },
      },
      measure: {
        executor: 'constant-arrival-rate',
        rate: RATE, timeUnit: '1s', duration: DURATION, startTime: '30s',
        preAllocatedVUs: 200, maxVUs: 2000,
        tags: { phase: 'measure' },
      },
    },
    thresholds: {
      // The NFR target, on the measured part only. A crossed threshold is reported, not hidden.
      'http_req_duration{phase:measure}': ['p(99)<20'],
      'http_req_failed{phase:measure}': ['rate<0.01'],
      'http_reqs{phase:measure}': ['count>0'],
      // Requests k6 could not even start because every virtual user was still waiting: the server fell behind.
      'dropped_iterations{scenario:measure}': ['count>=0'],
    },
    summaryTrendStats: ['avg', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
  };
}

/** Prints the usual summary and saves the numbers to tests/k6/results/<name>-<time>.json. */
export function report(name, data) {
  const stamp = new Date().toISOString().replace(/[:.]/g, '-');
  return {
    stdout: textSummary(data, { indent: ' ', enableColors: false }),
    [`tests/k6/results/${name}-${stamp}.json`]: JSON.stringify(data, null, 2),
  };
}
