// Load test for the token endpoint (Section 11.2). Run: k6 run tests/k6/token.js
// Requires a confidential client "bench" / "bench-secret" allowed the scope doctors:read.
import http from 'k6/http';
import { check } from 'k6';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';

export const options = {
  vus: 50,
  duration: '1m',
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(99)<20'], // NFR target: p99 under 20 ms
  },
};

export default function () {
  const res = http.post(`${BASE_URL}/token`, {
    grant_type: 'client_credentials',
    client_id: 'bench',
    client_secret: 'bench-secret',
    scope: 'doctors:read',
  });
  check(res, { 'status is 200': (r) => r.status === 200 });
}
