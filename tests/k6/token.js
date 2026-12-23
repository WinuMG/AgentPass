// Load test for the token endpoint (Section 11.2, Day 53): client credentials, the cheapest full token request
// (client check, signing, audit row).
//
//   k6 run -e BASE_URL=http://localhost:8091 tests/k6/token.js        (run from the repository root)
//
// Needs the dev profile's machine client "bench" / "bench-secret" (allowed doctors:read). See lib.js for RATE and
// DURATION, and docs/review/system-hardening/03-performance-optimization.md for measured numbers.
import http from 'k6/http';
import { check } from 'k6';
import encoding from 'k6/encoding';
import { BASE_URL, loadOptions, report } from './lib.js';

export const options = loadOptions();

const BASIC = `Basic ${encoding.b64encode('bench:bench-secret')}`;

export default function () {
  const res = http.post(`${BASE_URL}/token`, { grant_type: 'client_credentials', scope: 'doctors:read' },
    { headers: { Authorization: BASIC }, tags: { name: 'POST /token' } });
  check(res, { 'status is 200': (r) => r.status === 200 });
}

export function handleSummary(data) {
  return report('token', data);
}
