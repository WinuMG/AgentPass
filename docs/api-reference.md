# API reference

Every address AgentPass answers on. `ISSUER` is its public address (`AGENTPASS_ISSUER`, by default
`http://localhost:8080`). Apps should read the addresses from the discovery document instead of typing them in.

- **For apps, agents and APIs:** the [OAuth and OpenID Connect endpoints](#oauth-and-openid-connect). Stable.
- **For the admin console and scripts:** the [admin API](#admin-api).
- **For AgentPass's own pages:** the [page API](#page-api). Internal; it may change with the pages.
- Every answer carries `X-Correlation-Id`: quote it when you report a problem.

## OAuth and OpenID Connect

Requests are form posts (`application/x-www-form-urlencoded`); answers are JSON. Errors are
`{"error": "...", "error_description": "..."}` as RFC 6749 says. An app with a secret proves who it is with HTTP Basic or
with `client_id` and `client_secret` in the form; a public app sends only `client_id`. `503 temporarily_unavailable` with a
`Retry-After` header means AgentPass cannot reach its database or Redis: nothing was done, try again after that many seconds.

| Method and path | Standard | What it does | Who may call |
|---|---|---|---|
| `GET /.well-known/openid-configuration` | OIDC Discovery | Every address and feature AgentPass supports | Anyone |
| `GET /.well-known/oauth-authorization-server` | RFC 8414 | The same, for OAuth-only and MCP clients | Anyone |
| `GET /jwks.json` | RFC 7517 | The public keys that check a token's signature. Cache at most 5 minutes | Anyone |
| `GET` or `POST /authorize` | RFC 6749, 7636, 9207 | Starts a login; sends the browser back with a `code`, `state` and `iss` | The user's browser |
| `POST /token` | RFC 6749 and below | Gives tokens; see the table below | Registered apps and agents |
| `GET` or `POST /userinfo` | OIDC Core | `sub`, and with the `email` scope `email` and `email_verified` | An access token with `openid` |
| `POST /revoke` | RFC 7009 | Ends a refresh token (with its whole login) or an access token. Always 200 | The app the token belongs to |
| `POST /introspect` | RFC 7662 | Says whether a token is still good. **Uses up a single-use payment token** | Trusted APIs (`AGENTPASS_INTROSPECTION_CLIENTS`) |
| `POST /internal/api/tool-authorizations` | [ADR 0007](adr/0007-check-every-tool-call.md) | "May this tool act now?" **Uses up a single-use token.** Not published to the internet | Trusted APIs |
| `POST /register` | RFC 7591 | An app registers itself (JSON body), 10 tries per address per hour | Anyone, with few rights |
| `POST /bc-authorize` | OpenID CIBA, poll mode | An agent asks a user to approve one action | Agents |
| `POST /audit/events` | AgentPass's own | An API reports a tool call it allowed or refused (JSON body, answers 204) | Trusted APIs |

### `POST /token`

| `grant_type` | Send | You get |
|---|---|---|
| `authorization_code` | `code`, `redirect_uri`, `code_verifier` | Access token, ID token (with `openid`), refresh token (if the app may have one; agents never) |
| `refresh_token` | `refresh_token`, optional narrower `scope` | A new access token **and a new refresh token**; the old one stops working. Using it again ends the whole login |
| `client_credentials` | optional `scope` | An access token for the app itself, never for a person |
| `urn:ietf:params:oauth:grant-type:token-exchange` | `subject_token` (the user's), `actor_token` (the agent's), both `..._type` = `urn:ietf:params:oauth:token-type:access_token`, `resource`, `scope` | A 5-minute token that names the user (`sub`) and the agent (`act.sub`), for one API and only scopes the user allowed. Risky scopes are refused here |
| `urn:openid:params:grant-type:ciba` | `auth_req_id` | `authorization_pending`, `slow_down`, `access_denied`, `expired_token`, or, once, a single-use token |

| Lifetime | |
|---|---|
| Login code | 60 seconds, one use |
| Access and ID token | 15 minutes |
| Delegated (agent) token | 5 minutes |
| Approval request (CIBA) | 2 minutes |
| Refresh token | 30 days from the login, however often it is refreshed |

### Asking for an approval

`POST /bc-authorize` with `scope` (at least one risky scope), `login_hint` (the user's email), `binding_message` (what the
user reads), `resource`, and for `payments:write` the exact payment:

```json
[{"type": "payment", "order_id": "ord_1", "amount": 1450, "currency": "LKR", "payee": "medibot-pharmacy"}]
```

in `authorization_details` (RFC 9396). The user sees exactly these values, approves with a passkey, and the token carries
them, so it can pay this order and no other. The answer is `auth_req_id`, `expires_in` and `interval`; ask `/token` no
faster than `interval` seconds.

### Checking a token in your own API

1. Take the key named by `kid` from `/jwks.json`. Accept **ES256 only**, and only `typ: at+jwt`.
2. Check `iss` = `ISSUER`, `aud` = your API's own name, `exp`, and that `scope` has what the call needs.
3. For something that cannot be undone, also ask `/introspect`. A signature check alone keeps accepting a revoked token
   until it expires (5 minutes for agents, 15 for people). An API with tools for agents asks before every action instead:
   the next part.

[`medibot/mcp-server/auth.py`](../medibot/mcp-server/auth.py) is a complete example.

### Asking before a tool acts

`POST /internal/api/tool-authorizations`, JSON, with the API's own client id and secret (HTTP Basic). Ask right before
acting, after all your own checks: a yes uses the person's one-time approval up.

| Field | |
|---|---|
| `token` | The access token the agent sent you |
| `action` | The tool's name, as listed under `agentpass.resources[].actions` |
| `operation` | Only for an action that needs an approval: what you are about to do, **from your own data**, in the same form as `authorization_details` above |

| Answer | What to do |
|---|---|
| `200`, `decision: "allowed"`, and `jti` is the token's own | Act, once |
| `200`, `decision: "denied"` | Do nothing. `reasonCode` says why |
| `200`, `decision: "approval_required"` | Do nothing. Tell the agent what to ask the person for |
| `429` with `Retry-After` | Do nothing. The agent is over its limit; tell it how many seconds to wait. An approval it holds is still good |
| Anything else (`400`, `401`, `403`, `503`) or no answer | Do nothing. Do not ask again by yourself |

| `reasonCode` | Meaning |
|---|---|
| `allowed`, `approved` | Yes; `approved` when a person's approval was used up |
| `token_inactive` | Not made by AgentPass, expired, cancelled, or the consent, person or agent is stopped. The audit log says which |
| `wrong_audience`, `unknown_action`, `insufficient_scope` | The token is for another API, the tool is not listed, or the token lacks the tool's scope |
| `risky_scope`, `policy_action_approval` | A person must approve this first, because of the permission or because of a policy |
| `policy_scope_restriction`, `policy_time_window` | A policy forbids the permission, or the action at this time. An approval does not help |
| `policy_unreadable` | Somebody broke a policy in the database. Until it is repaired, its agents may do nothing |
| `approval_mismatch`, `approval_without_details`, `approval_used` | The approval is for something else, names nothing, or was used before |

AgentPass has written the audit row before it answers, so do not report the same decision to `/audit/events`.
[`medibot/mcp-server/agentpass_api.py`](../medibot/mcp-server/agentpass_api.py) is a complete example.

## Admin API

JSON under `/admin/api`, for a logged-in person with a role and a passkey or a 2-step login (otherwise `401`,
`403 forbidden` or `403 strong_login_required`). Each path needs a permission, and `403 not_allowed` means that the person's
roles do not have it. **Administrators** may do everything. **Auditors** may read everything (`GET`, and the playground).
**Developers** may use `/me` and `/agents`: they see and register only agents of their own, and another one is `404`. Changes need the `XSRF-TOKEN` cookie sent back in the `X-XSRF-TOKEN` header; the cookie comes
from `GET /api/auth/csrf`. There is no CORS: call it from AgentPass's own address.

| Path | Methods |
|---|---|
| `/me` | `GET` who is logged in, with roles and permissions |
| `/roles` | `GET` every role and what it may do |
| `/users?search&page&size` | `GET` |
| `/users/{id}` | `DELETE` (409 `user_in_use` while the person owns agents, 409 `last_admin`) |
| `/users/{id}/roles` | `PUT` `{"roles": ["DEVELOPER"]}`: exactly these from now on (409 `last_admin`; nobody changes their own) |
| `/users/{id}/disable`, `/users/{id}/enable` | `POST` |
| `/users/{id}/totp` | `DELETE` resets 2-step login |
| `/clients`, `/clients/{id}` | `GET`, `POST`, `PUT`, `DELETE` |
| `/clients/{id}/secret` | `POST` makes a new secret, shown once |
| `/clients/options`, `/agents/options`, `/policies/options`, `/audit/options` | `GET` the choices for the forms |
| `/agents`, `/agents/{id}` | `GET`, `POST`; `DELETE` one |
| `/agents/{id}/suspend` | `POST` `{"reason": "..."}` (1 to 200 characters, kept in the audit log). Everything the agent holds stops for good |
| `/agents/{id}/activate`, `/secret` | `POST` |
| `/agents/{id}/limit` | `PUT` `{"enabled": true, "perMinute": 60, "version": 0}` (409 `limit_changed`). `GET /agents/{id}` shows the limit, how much of this minute is used, and the policies for the agent |
| `/policies`, `/policies/{id}` | `GET`, `POST`; `PUT` with the `version` you read (409 `policy_changed`); `DELETE` ends it for good |
| `/policies/simulate` | `POST` `{"agentId": "...", "action": "pay", "at": "2027-01-04T10:00:00Z"}`: what AgentPass would decide, and which policy decides it. Nothing happens |
| `/consents?search&status&page` | `GET` |
| `/consents/{id}/revoke` | `POST` |
| `/security/summary?from&to` | `GET` how many tool calls were refused, limits reached and agents suspended; at most 30 days |
| `/security/events?from&to&type&page&size` | `GET` those events |
| `/audit?id&type&userId&agentId&from&to&result&page&size` | `GET`, newest first, at most 100 a page |
| `/keys`, `/keys/rotate`, `/keys/promote?force`, `/keys/{kid}` | `GET`, `POST`, `POST`, `DELETE` (see the README, "Signing key rotation") |

**A policy** has a `name`, a `type`, `config`, `appliesToAll` or `agentIds`, and `enabled`. A change counts for the next tool
call. The three types and their settings:

| `type` | `config` | What it does |
|---|---|---|
| `SCOPE_RESTRICTION` | `{"scopes": ["medicine:order"]}` | These permissions are refused |
| `TIME_WINDOW` | `{"actions": ["book_appointment"], "start": "08:00", "end": "18:00", "timeZone": "Asia/Colombo"}` | These actions work only in this time of the day. `start` is included, `end` is not, and it may pass midnight. It is about when the agent acts, not about the time of the appointment |
| `ACTION_APPROVAL` | `{"actions": ["book_appointment"]}` | A person approves each one. Only for bookings: payments need an approval anyway |

## Page API

Used by AgentPass's own React pages, with the session cookie and the same `X-XSRF-TOKEN` rule: `/api/auth/*` (sign-up,
login, 2-step, passkeys, logout), `/api/account/*` (passkeys, 2-step login, connected agents), `/api/consent` and
`/api/approvals`.

## Errors of the admin and page API

RFC 9457 problem details, for example:

```json
{"status": 400, "code": "validation_failed", "detail": "Please correct the highlighted fields",
 "errors": {"redirectUris": "..."}}
```

`code` never changes and is what programs should look at; `detail` is for people. `429` means too many tries: wait and try
again later. `503 temporarily_unavailable` means the same as for apps, above. A server error never says what went wrong
inside.

## Health and metrics

Not on the public address: `/actuator/health`, `/actuator/health/readiness`, `/actuator/health/liveness` and
`/actuator/prometheus` answer on the management port (9091) only.

## A complete example

One delegated tool call and one approved payment. The answers are real, from the demo; long values are shortened.

**1. MediBot swaps Kasun's token for a small one** (`$BASIC` is its client id and secret):

```bash
curl -u "$BASIC" http://localhost:8080/token \
  -d grant_type=urn:ietf:params:oauth:grant-type:token-exchange \
  -d subject_token="$KASUNS_TOKEN" -d subject_token_type=urn:ietf:params:oauth:token-type:access_token \
  -d actor_token="$MEDIBOTS_TOKEN" -d actor_token_type=urn:ietf:params:oauth:token-type:access_token \
  -d resource=https://mcp.medibot.local -d scope=appointments:book
```

```json
{"access_token": "eyJraWQi...", "issued_token_type": "urn:ietf:params:oauth:token-type:access_token",
 "token_type": "Bearer", "expires_in": 300, "scope": "appointments:book"}
```

Inside it, `sub` is Kasun, `act` is MediBot, `cid` is the consent:

```json
{"iss": "http://localhost:8080", "sub": "fadcc546-...", "act": {"sub": "agent-medibot-3ip5"},
 "aud": "https://mcp.medibot.local", "scope": "appointments:book", "cid": "7927c38d-...",
 "client_id": "agent-medibot-3ip5", "iat": 1798118286, "exp": 1798118586, "jti": "54d340a1-..."}
```

**2. The same with a risky scope is refused** (`scope=payments:write`): `400`

```json
{"error": "invalid_scope", "error_description": "use CIBA for payments:write"}
```

**3. MediBot asks Kasun to approve one payment:**

```bash
curl -u "$BASIC" http://localhost:8080/bc-authorize \
  -d login_hint=kasun@example.com -d scope=payments:write \
  --data-urlencode 'authorization_details=[{"type":"payment","order_id":"ord-08e3","amount":1450,"currency":"LKR","payee":"medibot-pharmacy"}]'
```

```json
{"auth_req_id": "7xeWmOSL...", "expires_in": 120, "interval": 5}
```

**4. It asks for the token every 5 seconds:**

```bash
curl -u "$BASIC" http://localhost:8080/token \
  -d grant_type=urn:openid:params:grant-type:ciba -d auth_req_id="$AUTH_REQ_ID"
```

Until Kasun decides: `400 {"error": "authorization_pending", "error_description": "The user has not decided yet"}`. After the
approval, once: `200 {"access_token": "eyJraWQi...", "token_type": "Bearer", "expires_in": 300, "scope": "payments:write"}`. Its
claims hold `"single_use": true` and the exact order, amount and payee.

**5. The tool server asks right before it pays, which uses the payment token up:**

```bash
curl -u "$API_ID:$API_SECRET" http://localhost:8080/internal/api/tool-authorizations \
  -H 'Content-Type: application/json' -d '{"token": "'"$PAYMENT_TOKEN"'", "action": "pay", "operation":
    {"type": "payment", "order_id": "ord_1", "amount": 1450, "currency": "LKR", "payee": "medibot-pharmacy"}}'
```

The first time `{"decision": "allowed", "reasonCode": "approved", ...}`; every later time
`{"decision": "denied", "reasonCode": "approval_used", ...}`. An API without tools can ask `/introspect` instead: active
the first time, inactive every later time.
