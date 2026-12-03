// Load test for token introspection (Day 53): what a resource server such as the MediBot tools pays for asking
// "is this token still good?" (signature, deny-list, consent and app checks).
//
//   k6 run -e BASE_URL=http://localhost:8091 tests/k6/introspect.js
//
// Needs the dev profile's clients: "bench" / "bench-secret" for the token, and the trusted API "medibot-mcp" /
// "medibot-mcp-secret", which may introspect. The token lives 15 minutes, longer than the test.
import http from 'k6/http';
import { check, fail } from 'k6';
import encoding from 'k6/encoding';
import { BASE_URL, loadOptions, report } from './lib.js';

export const options = loadOptions();

const API = `Basic ${encoding.b64encode('medibot-mcp:medibot-mcp-secret')}`;

export function setup() {
  const res = http.post(`${BASE_URL}/token`, { grant_type: 'client_credentials', scope: 'doctors:read' },
    { headers: { Authorization: `Basic ${encoding.b64encode('bench:bench-secret')}` } });
  if (res.status !== 200) {
    fail(`could not get a token to introspect: ${res.status}`);
  }
  return { token: res.json('access_token') };
}

export default function (data) {
  const res = http.post(`${BASE_URL}/introspect`, { token: data.token },
    { headers: { Authorization: API }, tags: { name: 'POST /introspect' } });
  check(res, { 'active': (r) => r.status === 200 && r.json('active') === true });
}

export function handleSummary(data) {
  return report('introspect', data);
}
