# MediBot MCP server

The "tool shop" for the MediBot demo: an [MCP](https://modelcontextprotocol.io) server (MCP Python SDK 2,
Streamable HTTP at `/mcp`) whose tools are protected by AgentPass access tokens. It accepts tokens; it never makes
them.

```bash
uv sync
uv run python server.py          # http://localhost:8000/mcp
uv run ruff check . && uv run pytest
```

## Settings (environment variables)

| Variable | Default | Meaning |
|---|---|---|
| `RESOURCE` | `https://mcp.medibot.local` | This server's name as an API. Tokens must have it in `aud`. It is the `resource` agents are registered with in AgentPass (`agentpass.resources`). |
| `AUTHORIZATION_SERVER` | `http://localhost:8080` | AgentPass's issuer, exactly as in `iss`: same host name and port (`localhost` and `127.0.0.1` are different issuers). If AgentPass runs elsewhere, e.g. on `8091`, set it to that. At startup the server checks it (see below). |
| `PUBLIC_URL` | `http://localhost:8000` | Where this server really is; the 401 points clients to `PUBLIC_URL/.well-known/oauth-protected-resource`. In production it equals `RESOURCE`. |
| `JWKS_URL` | `AUTHORIZATION_SERVER/jwks.json` | AgentPass's public keys. |
| `HOST`, `PORT` | `127.0.0.1`, `8000` | Where to listen. |
| `CLIENT_ID`, `CLIENT_SECRET` | `medibot-mcp`, none | This server's own AgentPass client, a trusted API (`agentpass.introspection-clients`). The `dev` profile registers `medibot-mcp` / `medibot-mcp-secret`. **Without a secret AgentPass cannot be asked, so every tool refuses every call.** |
| `TOOL_AUTHORIZATION_URL` | `AUTHORIZATION_SERVER/internal/api/tool-authorizations` | Where every tool asks "may I act now?". Must be https, except for localhost. AgentPass does not publish `/internal` to the internet: in a cluster, use its internal address (next row). |
| `ALLOW_CLUSTER_HTTP` | `false` | `true` lets `TOOL_AUTHORIZATION_URL` and `AUDIT_URL` use plain http when the host is a Kubernetes service, e.g. `http://agentpass.identity.svc:8080/internal/api/tool-authorizations`. The secret and the tokens then cross the cluster's network unencrypted, so allow only pods you trust there, or use a service mesh with TLS. |
| `AUDIT_URL` | `AUTHORIZATION_SERVER/audit/events` | Where this server reports the calls it blocked itself. The same https rule. |
| `PATIENT_LINKS` | none | Which demo record belongs to which AgentPass account: `<kasun's sub>=kasun,<nimal's sub>=nimal`. Account ids differ in every database. |

```bash
CLIENT_SECRET=medibot-mcp-secret PATIENT_LINKS="<kasun-sub>=kasun,<nimal-sub>=nimal" uv run python server.py
```

**Startup check.** The server reads `AUTHORIZATION_SERVER/.well-known/oauth-authorization-server` once at
startup. If AgentPass does not answer, or announces another issuer, it logs one plain warning naming the value to
set (`... Set AUTHORIZATION_SERVER=http://localhost:8091`), instead of every call failing with a silent 401. It
still starts: AgentPass may simply start later.

**Every tool asks AgentPass.** A token is checked here first, by signature. That cannot show that the user ended the
consent, an admin suspended the agent, or an approval was already used. So each tool asks AgentPass once more, right
before it acts, and does nothing without a clear yes. **If AgentPass is down, no tool works**, not even
`search_doctors`. This is the price of a kill switch that works at once (ADR 0007).

## How a request is checked

1. **No token, or a bad one:** `401` with
   `WWW-Authenticate: Bearer error="invalid_token", resource_metadata="<PUBLIC_URL>/.well-known/oauth-protected-resource"`.
   That page (RFC 9728) names AgentPass as the authorization server and lists the scopes.
2. **The token** (`auth.py`) must be:
   - a JWT signed with **ES256** by an AgentPass key. Only ES256 is accepted, so `alg: none` and HS256 tricks fail;
   - `typ: at+jwt` (an ID token is not an access token);
   - `iss` = `AUTHORIZATION_SERVER` and **`aud` = `RESOURCE`**: a token for any other API is refused;
   - not expired (30 s clock tolerance), with `sub`, `scope`, `client_id` and `jti`.

   Keys are cached. An unknown key id downloads them at most once a minute. If AgentPass can't be reached, tokens
   are refused rather than let in.
3. **Each call** (`policy.py`, applied by `gate.py` before the MCP SDK, then again inside the tool):
   - the token needs the tool's scope, else `403` with `error="insufficient_scope", scope="..."`, so the client knows
     exactly what to ask the user for;
   - tools that act for a person need a person behind the token: a program's own token (`sub` = `client_id`) gets
     `403`;
   - `get_patient_record(patient_id)`: `patient_id` must be the token's own `sub`, else `403` *"You can only see
     your own record"*. The AI chooses `patient_id` and can be tricked into asking for someone else, so it is never
     trusted. Every other id gets the same answer, so nobody learns whose records exist.
4. **Who:** tools use `sub` (the person) and `act.sub` (the AI agent acting for them).

5. **May it act now?** After every other check, right before acting, the tool asks AgentPass
   (`POST /internal/api/tool-authorizations`, `agentpass_api.authorize_tool`) with the token, the tool's name and,
   for a payment, exactly what will be paid. AgentPass looks at the token, the agent, the consent and the approval
   as they are at this moment, writes the audit row, and answers:

   | Answer | What the tool does |
   |---|---|
   | `allowed`, about this very token (`jti`) | Acts |
   | `denied` | Nothing. The caller gets the reason in words and as data: `{"error": "token_inactive", "message": "..."}` |
   | `approval_required` | Nothing. The caller gets structured data: `{"error": "approval_required", "operation": {...}}`, so it can ask the person for exactly that |
   | `429` | Nothing. "Try again in 17 seconds" |
   | Anything else, or no answer in 5 seconds | Nothing |

   It is never asked twice for one call: a lost answer may have used an approval up. All calls share one HTTP client.

A call that **this server** refused (each 403, and each of its own refusals inside a tool) is reported to AgentPass
(`POST /audit/events`, `mcp.access_denied` with user, agent, tool and reason) and shows as a red row on the console's
Audit page. The report is sent after the answer, so it never slows or changes it. At most 8 reports run at once, and
one request makes at most 5. What **AgentPass** decided is already in its log, so it is not reported again.

Every tool call is also **logged here**: tool, `sub`, `act`, outcome and time. The token, the
arguments and the data are never logged.

## Tools

| Tool | Scope | What it does |
|---|---|---|
| `search_doctors(specialty?, date?)` | `doctors:read` | Doctors (made-up data in `data.py`), with free times on a date (YYYY-MM-DD). |
| `book_appointment(doctor_id, date_time)` | `appointments:book` | Books a free slot within 90 days for the token's person; records the agent as `booked_by`. Times are Sri Lanka time unless an offset is given. |
| `order_medicine(items)` | `medicine:order` | `items` = `[{"name": "paracetamol 500mg (10)", "quantity": 2}]` (1–10 medicines, 1–10 of each). **The server prices it**; a price sent by the AI is refused. Answers with the order's `id`, `total_lkr` and `payee`. At most 20 unpaid orders per person. |
| `pay(order_id, amount, payee)` | `payments:write` | Pays one of the person's own orders. See below. |
| `get_patient_record(patient_id)` | `records:read` | The person's own record (see `PATIENT_LINKS`). |

### How `pay` decides

A payment needs the token AgentPass issues after the person approved it on their phone (CIBA): `single_use: true`,
good for one action. AgentPass says yes to it **once only**.

1. Checks that need no AgentPass come first, because its yes uses the approval up, and a typo by the AI must
   not cost the person their approval:
   - the order exists and belongs to the token's person (someone else's order gets the same "No such order");
   - it is not yet paid;
   - `amount` is exactly the order's total (whole rupees);
   - `payee` is exactly the order's payee;
   - the token says `single_use: true`;
   - the token names **exactly this payment** (`authorization_details`, RFC 9396): one `payment` with this
     `order_id`, this `amount`, `currency` LKR and this `payee`. These are the values the person saw on the phone,
     so an approval for one order can never pay another, not even one with the same amount. A token without them,
     or with others, is refused (`approval_without_details` / `approval_mismatch`).
2. Then it asks AgentPass, with the payment from its own order. AgentPass compares it with what the person approved,
   uses the approval up and writes the audit row. No clear yes means no payment.
3. The order is marked paid under a lock that re-checks everything, so one order can never be paid twice, even by
   two different approvals at the same moment.

**Medicine orders can be repeated safely.** MediBot sends an `Idempotency-Key` header with an order. The same person
with the same key gets the first order back instead of a second one; the same key with other medicines is refused.

## Tests

`uv run ruff check . && uv run ruff format --check . && uv run pytest`. No AgentPass is needed: tokens are signed
with a test key (`tests/conftest.py`: `make_token(**claims)`, and the key download is replaced by a monkeypatch),
and AgentPass's tool check and `/audit/events` are faked with its real single-use rule.

- `test_attacks.py`: forged, tampered, expired, `alg: none`, wrong-audience tokens and the rest (401); a missing
  scope (403); Kasun asking for Nimal's record (403, reported); a tool still refusing when the gate is bypassed.
- `test_orders_and_payments.py`: server-side prices, a reused payment token, a wrong amount or payee (refused without
  using up the approval), someone else's order, every answer that is not a yes, two payments at once.
- `test_freshness.py`, `test_allowed_calls.py`: every tool asks once, acts only after a yes, and does nothing with a
  dead token or without an answer; a call that cannot work never costs an approval.
- `test_agentpass_api.py`, `test_logs.py`: the calls to AgentPass fail safe, are capped, and never log a token.

Data is in memory and resets on restart.
