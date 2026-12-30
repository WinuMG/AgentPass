// Load test for the check before every tool (ADR 0007): what the MediBot tools pay for asking "may this tool act now?"
// (token, deny-list, consent, agent, limit, policies, and an audit row that is saved before the answer).
//
//   TOKEN=$(uv run python tests/k6/agent_token.py)
//   k6 run -e BASE_URL=http://localhost:8080 -e TOKEN=$TOKEN tests/k6/tool-authorization.js
//
// Needs scripts/seed_demo.py. The token lives 5 minutes, longer than the test, and agent_token.py switches off the limit
// of the demo agent: otherwise almost every answer would be 429.
import http from 'k6/http';
import { check, fail } from 'k6';
import encoding from 'k6/encoding';
import { BASE_URL, loadOptions, report } from './lib.js';

export const options = loadOptions();

const API = `Basic ${encoding.b64encode('medibot-mcp:medibot-mcp-secret')}`;
const BODY = JSON.stringify({ token: __ENV.TOKEN, action: 'search_doctors' });

function ask() {
  return http.post(`${BASE_URL}/internal/api/tool-authorizations`, BODY, {
    headers: { Authorization: API, 'Content-Type': 'application/json' },
    tags: { name: 'POST /internal/api/tool-authorizations' },
  });
}

export function setup() {
  const res = ask();
  if (res.status !== 200 || res.json('decision') !== 'allowed') {
    fail(`the token of agent_token.py does not work: ${res.status}`);
  }
}

export default function () {
  check(ask(), { 'allowed': (r) => r.status === 200 && r.json('decision') === 'allowed' });
}

export function handleSummary(data) {
  return report('tool-authorization', data);
}
