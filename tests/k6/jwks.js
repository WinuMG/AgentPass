// Load test for the public keys (Day 53): every API that checks AgentPass tokens downloads /jwks.json (and keeps it
// for 5 minutes).
//
//   k6 run -e BASE_URL=http://localhost:8091 tests/k6/jwks.js
import http from 'k6/http';
import { check } from 'k6';
import { BASE_URL, loadOptions, report } from './lib.js';

export const options = loadOptions();

export default function () {
  const res = http.get(`${BASE_URL}/jwks.json`, { tags: { name: 'GET /jwks.json' } });
  check(res, { 'keys published': (r) => r.status === 200 && r.json('keys').length >= 1 });
}

export function handleSummary(data) {
  return report('jwks', data);
}
