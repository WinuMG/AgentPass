# AgentPass

[![CI](https://github.com/WinuMG/AgentPass/actions/workflows/ci.yml/badge.svg)](https://github.com/WinuMG/AgentPass/actions/workflows/ci.yml)
[![Coverage](https://img.shields.io/badge/coverage-94%25-brightgreen)](docs/final-audit/09-testing-results.md)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)

**An OAuth 2.1 and OpenID Connect identity server for people and AI agents, built from scratch in Java.**

> **Demo video (3 minutes):** not recorded yet. The link goes here. Until then: [the demo script](docs/demo/README.md).

Today an AI agent that "acts for you" usually gets your full access. With AgentPass it gets its own identity, a small token
for one tool at a time, and it has to ask you, on your phone, before it does anything risky. Every step is in an audit log
that nobody can change.

```mermaid
flowchart LR
  person([Person]) -->|login, consent, approvals| ap
  admin([Admin]) -->|console| ap
  apps["Your apps"] -->|OpenID Connect| ap
  ap["<b>AgentPass</b><br/>Java 21, Spring Boot, React"]
  medibot["MediBot<br/>demo AI agent"] -->|token exchange, CIBA| ap
  medibot -->|one small token per tool| mcp["MCP tool server"]
  mcp -->|checks every token| ap
  ap --> pg[(PostgreSQL)]
  ap --> redis[(Redis)]
```

More detail: [architecture](docs/architecture.md).

## What it does

- **People** sign up and log in with a password (Argon2id), a passkey, or a password and a 6-digit code. They see which apps
  and agents may act for them and can take that back at any moment.
- **Apps** log people in with the standard OpenID Connect code flow and PKCE. Refresh tokens change at every use, and a stolen
  one ends the whole login. An app can register itself with few rights.
- **AI agents** have an owner, allowed and risky permissions, and an end date. They act for a person only with a delegated
  token (RFC 8693) that names both, works for one API, and lives 5 minutes.
- **Risky actions**, such as a payment, wait until the person approves exactly that order, amount and payee with a passkey
  (OpenID CIBA). The token for it works once.
- **MCP tool servers** use AgentPass for authorization: metadata, client registration, and tokens bound to one API.
- **Control while an agent works.** Every tool asks AgentPass right before it acts. *Suspend* ends everything an agent holds for
  good, policies forbid an action, limit it to certain hours or make a person approve it, and a limit stops an agent in a loop.
- **Administrators, developers and auditors** use a web console, each with their own rights: users, apps, agents, policies, a
  Security page, a playground to try a rule, and the append-only audit log.
- **Operators** get automatic signing key rotation, metrics, traces, alerts, Docker Compose and a Helm chart.

## Quick start

You need [Docker](https://docs.docker.com/get-docker/) and git.

```bash
git clone https://github.com/WinuMG/AgentPass.git && cd AgentPass
cp deploy/.env.example deploy/.env      # then put a master key in it, made with: openssl rand -base64 32
docker compose -f deploy/docker-compose.yml --profile app up -d --build --wait
```

- **AgentPass** is on http://localhost:8080: create an account there.
- **The admin console** is on http://localhost:5173/console. How to make the first admin: [Admin console](#admin-console).
- A port is taken? Set `AGENTPASS_PORT` or `CONSOLE_PORT` in `deploy/.env`. Every port is open to this computer only.

**With the MediBot demo** (also needs [uv](https://docs.astral.sh/uv/) and a Gemini API key) it is three steps, written at
the top of [`deploy/docker-compose.demo.yml`](deploy/docker-compose.demo.yml). To run it for an audience, with a phone:
[docs/demo](docs/demo/README.md).

## Results

Measured on one laptop (Core i7-13620H, 16 GB): the tests and the check before a tool on 31 December 2026, the rest on
24 December with version 1.0. Nothing here is a certification.

| What | Result |
|---|---|
| OpenID conformance, Basic OP plan | 35 modules: 21 passed, 5 warnings, 4 skipped, 4 for a person to confirm, 1 failed on purpose ([why](docs/final-audit/09-testing-results.md#openid-conformance)) |
| Load, `POST /token` | 2,985 requests a second, no errors, median 3.3 ms, p99 164 ms. The target of 20 ms is missed ([numbers](tests/k6/RESULTS.md)) |
| The check before each tool | At 300 a second: median 10.6 ms, p99 33 ms. The target of 20 ms is missed |
| Tests | 1,103 server, 269 front end, 362 Python, 27 journeys in a real browser: all pass ([version 1.1](docs/testing/v1.1-results.md)) |
| Line coverage | 95% of the server, at least 92% in each core package |

## Documentation

| For | Read |
|---|---|
| Admins | [User guide](docs/user-guide.md), with pictures of the console |
| Developers of apps and APIs | [API reference](docs/api-reference.md) |
| Whoever changes the code | [Development rules](docs/development-rules.md) |
| Whoever runs it | [Deployment guide](docs/deployment-guide.md): settings, https, backups, updates, alarms |
| Architects and security reviewers | [Architecture](docs/architecture.md), [threat model](docs/threat-model.md), [decision records](docs/adr), [database schema](docs/database-schema.md) |
| Everyone | [Known limitations](docs/known-limitations.md), [release notes](docs/release-notes.md) |
| Acceptance | [Proof for every requirement](docs/acceptance.md), [final audit](docs/final-audit/12-final-handover-report.md), [earlier hardening review](docs/review/system-hardening/10-production-readiness-report.md) |

## Repository layout

| Path | What it is | Stack |
|---|---|---|
| [`server/`](server) | The identity server | Java 21, Spring Boot 4, PostgreSQL, Redis |
| [`server/src/main/frontend/`](server/src/main/frontend) | User pages: login, sign-up, account, consent, approvals (served by the server) | React 19, TypeScript, Vite |
| [`console/`](console) | Admin console | React 19, TypeScript, Vite |
| [`medibot/mcp-server/`](medibot/mcp-server) | Demo tool server (an API that trusts AgentPass) | Python, MCP SDK |
| [`medibot/agent/`](medibot/agent) | Demo AI agent | Python, LangGraph |
| [`deploy/`](deploy) | Docker Compose, Helm chart, Prometheus, Grafana and Tempo set-up | Docker, Kubernetes |
| [`scripts/`](scripts) | `seed_demo.py`: demo accounts with every role, the MediBot agent and a policy | Python |
| [`tests/browser/`](tests/browser) | 27 journeys through the running system in a real browser | Python, Playwright |
| [`tests/e2e/`](tests/e2e) | The MediBot story and parallel requests, over HTTP | Python, pytest |
| [`tests/conformance/`](tests/conformance) | OpenID conformance: how to run it, and the results | |
| [`tests/k6/`](tests/k6) | Load tests and the results | k6 |
| [`tests/security/`](tests/security) | ZAP scan, log check, threat model check | |
| [`tests/demo-client/`](tests/demo-client) | A small "customer" app that logs in through AgentPass | Python, Flask |
| [`tests/scripts/`](tests/scripts) | `delegation.py`: the whole delegation flow in one command | Python |

## Develop

Java 21 (Temurin), Docker Desktop, Node.js 22+, Python 3.12+ with [uv](https://docs.astral.sh/uv/), and k6 for the load
tests. Maven is not needed: the server uses the Maven Wrapper.

```bash
# 1. Database and cache
docker compose -f deploy/docker-compose.yml up -d

# 2. Master key (encrypts the token-signing keys in the database). Required, see "Master key" below.
export AGENTPASS_MASTER_KEY="$(openssl rand -base64 32)"      # PowerShell: $env:AGENTPASS_MASTER_KEY = "..."

# 3. Identity server on http://localhost:8080 (also serves the user pages: /login, /signup, /account)
#    The dev profile registers the test client test-app / test-secret.
cd server
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev     # Windows: mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=dev"

# 4. Optional, while working on the user pages: live reload on http://localhost:5174 (proxies /api to :8080)
cd server/src/main/frontend
npm install
npm run dev

# 5. Admin console on http://localhost:5173 (proxies /admin/api and /api to the server; see "Admin console")
cd console
npm install
npm run dev
```

Check it is up: `curl http://localhost:9091/actuator/health` (health and metrics are on their own port,
`MANAGEMENT_PORT`, see [Monitoring](#monitoring)).

**Build and test**, as CI does it:

```bash
cd server && ./mvnw verify          # builds the user pages, then checkstyle, tests, JaCoCo, SpotBugs
cd server && ./mvnw verify -Dskip.installnodenpm -Dskip.npm   # same, without rebuilding the user pages
cd server/src/main/frontend && npm run lint && npm test && npm run build
cd console && npm run lint && npm test && npm run build
cd medibot/mcp-server && uv run ruff check . && uv run pytest
cd medibot/agent && uv run ruff check . && uv run pytest
uv run ruff check scripts tests      # from the repo root
```

These need the running system: [`tests/e2e`](#demo-set-up-and-the-end-to-end-test), [`tests/browser`](tests/browser/conftest.py),
[`tests/k6`](tests/k6), [`tests/conformance`](tests/conformance/README.md) and [`tests/security`](tests/security/README.md).

## Reference

How each part works and which settings it has:

- **Running it:** [master key](#master-key) · [signing key rotation](#signing-key-rotation) ·
  [behind a reverse proxy](#behind-a-reverse-proxy) · [several copies](#running-several-copies-kubernetes-helm) ·
  [monitoring](#monitoring)
- **People and admins:** [passkeys](#passkeys) · [two-step verification](#two-step-verification-totp) ·
  [admin console](#admin-console) · [audit log](#audit-log)
- **Apps and APIs:** [tokens](#tokens) · [login options](#login-options-for-apps-openid-connect) ·
  [apps that register themselves](#apps-that-register-themselves-post-register) ·
  [tokens for one API](#tokens-for-one-api-resource-rfc-8707)
- **Agents:** [AI agents](#ai-agents) · [MediBot](#medibot-agent) ·
  [demo set-up and the end-to-end test](#demo-set-up-and-the-end-to-end-test)

### Master key

`AGENTPASS_MASTER_KEY` is the AES-256 key that encrypts the private signing keys and the 2-step login secrets
before they are stored. It must be Base64 of exactly 32 random bytes; the server refuses to start otherwise.

- Generate it with a secure random source: `openssl rand -base64 32`, or
  `python -c "import secrets,base64;print(base64.b64encode(secrets.token_bytes(32)).decode())"`.
  Do not use PowerShell's `Get-Random`: it is not a cryptographic random generator.
- Keep it out of git (`.env` files are ignored). In IntelliJ, set it under Run Configuration → Environment variables.
- Keep the same value across restarts: with a different key the stored signing key cannot be decrypted and the
  server stops at startup. Losing the key means deleting the `signing_keys` rows, which ends all issued tokens, and
  everyone with 2-step login has to set it up again.
- Tests use a fixed test-only key from `server/src/test/resources/application.properties`.

### Signing key rotation

AgentPass changes its token-signing key without breaking tokens it has already given out (FR-17). A key goes
`next → active → retired → deleted`:

1. **next**: a new key is published in `/jwks.json` but does not sign yet, so every API can download it first.
2. **active**: after at least a day (by hand: at least 10 minutes, longer than the 5-minute `/jwks.json` cache) it
   starts signing. The old key becomes **retired**: it signs nothing, but stays published, so its tokens still check
   out (a token names its key with `kid`).
3. **deleted**: once every token it signed has expired (the longest token lifetime, 15 minutes, plus a 1-hour
   margin).

A daily job (03:15 server time) does all of this by itself: a next key when the active key is 30 days old, the promote
a day later, and the cleanup. Settings: `agentpass.keys.*` in `application.yml` (`AGENTPASS_KEY_ROTATION_CRON=-` turns
the job off). With several servers, each runs the job, but the database lets only one make each change, and every
server follows the new active key within a minute.

Admins can do each step by hand (admin login, as for the console):

| Request | What it does |
|---|---|
| `GET /admin/api/keys` | Every key: kid, status, times. Never any key material. |
| `POST /admin/api/keys/rotate` | Publishes a next key (409 `next_key_exists` if one is waiting). |
| `POST /admin/api/keys/promote` | The next key starts signing (409 `next_key_too_new` within 10 minutes). |
| `POST /admin/api/keys/promote?force=true` | The same, at once. For emergencies: an API that has not seen the new key yet refuses new tokens until it downloads `/jwks.json` again (MediBot's tool server: within a minute). |
| `DELETE /admin/api/keys/{kid}` | Deletes a **retired** key at once: its tokens stop working. |

**If the signing key leaks:** `rotate`, then `promote?force=true`, then `DELETE` the old (now retired) kid. Tokens
signed with the leaked key stop working at once in AgentPass, and at each API when its copy of `/jwks.json` expires
(at most 5 minutes); users of those tokens simply get new ones. Every step is in the audit log (`key.created`,
`key.promoted`, `key.deleted`).

### Behind a reverse proxy

The per-address limits (login, passkeys, `POST /register`) and the audit log need the **client's** address. Behind
nginx or a Kubernetes ingress every connection comes from the proxy, so without help one attacker's failed logins
would block login for everybody behind it. Set `AGENTPASS_TRUSTED_PROXIES` to the proxy's addresses
(comma-separated IPs or CIDR ranges, e.g. `10.0.0.5, 10.1.0.0/16`; Helm: `config.trustedProxies`):

- Only a connection **from** one of them may tell AgentPass the client's address (`X-Forwarded-For`) and that the
  client used HTTPS (`X-Forwarded-Proto`). The right-most address that is not a trusted proxy is the client, so a
  client cannot put a made-up address in front.
- Empty (the default) trusts nobody: the connection's own address counts and the headers are ignored. This is
  right when clients connect directly (local development), and wrong behind a proxy.
- Never list a range that clients can connect from. Spring Boot's own default (every private address) is replaced
  on purpose.

### Running several copies (Kubernetes, Helm)

The Helm chart (`deploy/helm/agentpass`) runs two copies behind one Service. They share everything through
PostgreSQL and Redis:

- **Browser sessions are kept in Redis** (Spring Session, keys `agentpass:session:*`), so a login made on one copy
  works on the other and survives a restart. The cookie keeps its name `AGENTPASS_SESSION` and its rules
  (`HttpOnly`, `SameSite=Lax`, `Secure` when `COOKIE_SECURE=true` or the request came over https). Endpoints that
  apps and APIs call (`/token`, `/introspect`, `/jwks.json`, ...) never create a session.
- **Caches are short and announced.** Each copy keeps apps for 30 s and public keys for 60 s; a change is announced
  through Redis (`agentpass:events:*`) right after it is saved, so the other copies drop their copy at once.
- **Redis** holds sessions and one-time codes: give it a password and TLS wherever others can reach it
  (`REDIS_USERNAME`, `REDIS_PASSWORD`, `REDIS_SSL=true`; Helm: `secrets.redisUsername`, `secrets.redisPassword`,
  `config.redisSsl`).
- Required chart values: `config.issuer` must be `https://` (TLS ends at the ingress); `secrets.dbPassword` and
  `secrets.masterKey` have no defaults, unless `secrets.existingSecret` names a Secret you made yourself. `config.webauthn.rpId` / `config.webauthn.origins` default to the issuer's
  host and origin, so passkeys work without extra settings.
- The container runs as a non-root user with a read-only file system (`/tmp` is a small writable volume), no extra
  Linux capabilities, and stops gracefully (in-flight requests get up to 30 s).

Database and Redis calls fail fast during an outage (Redis 2 s, a database connection 3 s) instead of waiting a
minute, and every security check that needs them answers "no". The caller gets `503 temporarily_unavailable` with
`Retry-After` (`web/OutageAnswers`), and AgentPass carries on by itself when they are back
([what happens when something stops](docs/deployment-guide.md#when-something-stops)).

### Passkeys

Users can add passkeys (fingerprint, face or PIN) on the account page and log in with them without typing an
email. Passkeys only work for one site, set by:

- `AGENTPASS_WEBAUTHN_RP_ID`: the domain (default `localhost`). Never an IP address, so open
  `http://localhost:8080`, not `http://127.0.0.1:8080`.
- `AGENTPASS_WEBAUTHN_ORIGINS`: the exact page origins, comma-separated (default
  `http://localhost:8080,http://localhost:5174`; `:5174` is the Vite dev server). In production: your `https://`
  origin. The server refuses to start when an origin does not belong to the rp id.

Adding a passkey needs a login from the last 10 minutes, so a stolen session cannot plant a permanent way back in.
To try it without a fingerprint reader: Chrome DevTools → ⋮ → More tools → WebAuthn → "Enable virtual authenticator
environment" → add an authenticator (ctap2, internal, resident keys and user verification on).

### Tokens

- **Access tokens** are ES256 JWTs (`typ: at+jwt`) that live 15 minutes (`agentpass.access-token-ttl`).
- **Refresh tokens** are random strings, stored only as a SHA-256 hash, and **rotated on every use**: each
  `grant_type=refresh_token` call answers with a new access token *and* a new refresh token, and the old one is
  used up. Apps must never send the same refresh token twice. If the answer to a refresh is lost (network error),
  the token is already used up and the user has to log in again.
- A reused refresh token is treated as stolen: AgentPass cannot tell the thief from the real user, so it revokes
  the **whole family** (every token that came from that login). The real user simply logs in again.
- **A family takes its access tokens with it.** Each refresh token row remembers the access token issued with it
  (its `jti`). Whenever a family ends (reuse, `/revoke`, an admin disabling the user, a revoked agent consent), those
  access tokens go on the Redis deny-list right after the database commits, so `/userinfo`, `/introspect` and Token
  Exchange refuse them at once. APIs that only check signatures locally still accept them until they expire.
- **A login code used twice** (RFC 6749, 4.1.2) means two parties have it: the second use gets the same
  `invalid_grant` as any bad code, and everything the first use got (its refresh token family and access token) is
  revoked, with a blocked `authorization_code.reuse_detected` audit row. A used code leaves a marker
  (`authcode-used:<sha256>`) in Redis for 15 minutes; the code itself is gone at once.
- **A deleted app's tokens stop at once**: every check (`/userinfo`, `/introspect`, Token Exchange) refuses a token
  whose app no longer exists, or was registered again under the same id after the token was issued.
- A family has an **absolute lifetime** of 30 days from login (`agentpass.refresh-token-ttl`): refreshing does
  not extend it. A refresh may narrow the access token's scopes with `scope`; the refresh token keeps its
  original scopes, minus any scope an admin has since removed from the app (see "Apps page" below).
- **Revoke and introspect.** `POST /revoke` (RFC 7009) lets an app cancel its own token at logout: a refresh token
  takes its whole family with it, an access token goes on a Redis deny-list until it would have expired. The answer
  is always 200. `POST /introspect` (RFC 7662) tells an API whether a token is still active; only clients listed in
  `agentpass.introspection-clients` (`AGENTPASS_INTROSPECTION_CLIENTS`, default `medibot-mcp`, the MediBot MCP server) may ask.
- **Old refresh tokens are cleaned up.** Every night (`agentpass.refresh-token-purge-cron`, default 03:45) rows
  whose family ended more than a day ago are deleted, in batches of 1,000. They were already refused; a deleted
  token gets the same `invalid_grant`.
- **Wrong app secrets are limited.** After 50 wrong app secrets from one IP address within 15 minutes
  (`agentpass.client-auth-max-failures`), further wrong ones from it get `429 invalid_client` with
  `Retry-After`, and one audit row is written. The right secret always works, so an attacker cannot lock a real app
  out, even one behind the same address. AI agents never get refresh tokens, even if their app record were changed to allow the grant.
- **Client credentials** (`grant_type=client_credentials`) are for programs, not people: only confidential
  clients that have the grant type, `sub` is the client id, there is no refresh or ID token. Without a `scope`
  parameter the token gets every scope the client is allowed, except the user scopes `openid`, `profile` and
  `email`, which a machine can never hold.

### Two-step verification (TOTP)

Users turn it on at `/account/totp` (needs a login from the last 10 minutes): scan the QR code with Google
Authenticator, Microsoft Authenticator or similar, and type one code to confirm. From then on a password login asks
for a 6-digit code at `/mfa`; a passkey login does not (a passkey is already two factors). Each code works once.
Five wrong codes end the attempt, and the same limit per account stops guessing across many sessions. The secret is
stored encrypted with the master key.

There are no recovery codes yet. A user who loses their phone asks an admin, who checks who is asking and then uses
**Reset 2-step** in the console (`DELETE /admin/api/users/{id}/totp`).

### Admin console

The console (`console/`) uses the Admin API at `/admin/api/*`. It has no login form of its own: a person with a
console role logs in on the AgentPass login page, with a **passkey or password + 2-step verification**. A password-only
login gets `403 strong_login_required`. There is no sign-up for admins; make the first one in the database, and give
all other roles on the **Users** page:

```sql
INSERT INTO user_roles (user_id, role) SELECT id, 'ADMIN' FROM users WHERE email = 'you@example.com';
```

**Logging in from the console:** "Open AgentPass login" opens `/login?to=console` in the same tab. After the login
(and the 2-step code), a person with a console role and a strong login is sent straight back to the console; everyone
else lands on their Account page. The console's address comes from AgentPass's setting `AGENTPASS_CONSOLE_URL` (default
`http://localhost:5173`; https, or plain http on localhost only), never from the link, so the login page cannot be
used to send people to another site. People with a role also find an **Open the admin console** button on their
Account page.

**Roles** ([ADR 0006](docs/adr/0006-console-roles.md)): an *administrator* may do everything, a *developer* registers
agents of their own and sees only those, an *auditor* sees everything and changes nothing. A role that is given or
taken away counts from the next request.

The console relies on the session cookie (`SameSite=Lax`, HttpOnly), and the Admin API never allows CORS with
cookies. In development Vite proxies `/admin/api` and `/api` to `AGENTPASS_URL` (default `http://localhost:8080`;
for example `AGENTPASS_URL=http://localhost:8090 npm run dev`). **In production the console must be served from the
same site as AgentPass**, because the login cookie is sent to no other host. The built console therefore always lives under
`/console/`: `console/Dockerfile` serves it with nginx, and the Helm chart's ingress sends `/console` there and
everything else to AgentPass (it refuses a `config.consoleUrl` on another host).

**Agent page** (`/agents/<id>`): what the agent may do, the policies for it, its limit and how much of this minute is used, and
*Suspend* with a reason. **Policies** (`/policies`), **Playground** (`/playground`) and **Security** (`/security`) are described in the
[user guide](docs/user-guide.md#for-admins); their addresses are in the [API reference](docs/api-reference.md#admin-api).

**Users page:** disable, enable, reset 2-step login, and **Delete** (the admin types the email first). Deleting ends
the person's logins and tokens and removes their passkeys and consents; audit rows stay. Someone who still owns AI
agents cannot be deleted until those agents are (409); disable them instead. Nobody can disable or delete the last active admin, not even two admins doing it to each other at the same moment.

Disabling an account takes effect at once everywhere: it cannot log in, its sessions stop working, its refresh
tokens are revoked, and `/userinfo` and `/introspect` treat its access tokens as inactive.

**Apps page** (`/apps`): admins register, edit and delete OAuth clients instead of writing SQL.

- A confidential app's secret is shown **once**, right after it is created or rotated ("Rotate secret" on the edit
  page; the old secret stops working at once). AgentPass stores only its SHA-256 hash. The console keeps the secret
  in page memory only (never in the URL, browser storage or history) and forgets it after "I have saved it".
- Redirect URIs must be exact `https://` URLs (plain `http://` only for `localhost`, `127.0.0.1` and `[::1]`), with
  no wildcards, `#fragment` or user name. They are compared letter by letter at `/authorize`.
- Id and type cannot change after creation. Deleting an app also deletes its refresh tokens and the consents users
  gave it; the console asks the admin to type the client id first.
- **Changes apply to existing logins.** Removing a scope or grant type from an app counts at the next token
  refresh: the scope is gone from the new access token and, for good, from the new refresh token; when nothing is
  left the refresh is refused (`invalid_grant`) and the login ends. Asking for a scope the token no longer holds is
  `invalid_scope`. Access tokens already issued keep working until they expire (15 minutes).
- **Require PKCE** is on for every app. Only a confidential app may turn it off, and then each `/authorize` request
  without PKCE must ask for `openid` and send a `nonce` (OAuth 2.1, Section 7.5.1). A `code_challenge` that is sent is
  always checked, and a `code_verifier` for a code issued without one is refused (a downgrade). Turn it off only for
  clients that cannot send PKCE, such as the OpenID conformance suite; public apps can never turn it off.

### Login options for apps (OpenID Connect)

`/authorize` takes the request as a link (`GET`) or as a form post (`POST`, OIDC Core 3.1.2.1). An app can also ask:

| Parameter | What happens |
|---|---|
| `prompt=login` | The user logs in again even if already logged in. The login they then make counts once; the next `prompt=login` asks again. |
| `max_age=N` | A login older than N seconds must be done again. `auth_time` in the ID token says when the user logged in. |
| `prompt=none` | No page is ever shown: a logged-out user gives `login_required`, a missing consent gives `consent_required`, sent back to the app with its `state`. |
| `prompt=consent` | The consent page is shown even if the user allowed the app before. |
| `prompt=select_account` | Accepted; a session holds one account, so there is nothing to choose. |

`none` with any other `prompt` value, an unknown value or a `max_age` that is not a whole number is
`invalid_request`. Request objects (`request`, `request_uri`) are not supported and are refused with
`request_not_supported` / `request_uri_not_supported` rather than ignored; discovery says so
(`request_parameter_supported: false`, `request_uri_parameter_supported: false`).

### AI agents

An agent such as MediBot has its own identity (FR-10): an owner, the scopes it could ever have, which of those are
**risky** (each such action is approved by the user, one at a time), and an end date. Admins register agents on the
console's **Agents** page or with `POST /admin/api/agents`.

- Every agent is also a confidential client (`agent-<name>-<4 letters>`), with grant types `authorization_code`
  (PKCE always), `client_credentials`, Token Exchange and CIBA. There is no
  `refresh_token`, so no token outlives a user's permission. The secret is shown once.
- Each agent has its own **API resources** (for example `https://mcp.medibot.local`, 1–5 exact https URLs): its
  delegated tokens are only ever addressed to these. Agents registered before this was added have none and must be
  registered again before they can exchange tokens.
- The end date is required and at most one year away. Risky scopes must be allowed scopes, and `openid`, `profile`
  and `email` are never risky (the database checks the first rule too).
- A suspended, revoked or expired agent, or one whose owner's account is disabled, stops at once: client
  authentication fails with the same answer as a wrong secret, `/authorize` answers `unauthorized_client`, and
  `/introspect` and `/userinfo` treat its tokens as inactive. APIs that check JWTs themselves still accept a token
  until it expires (5 minutes for a delegated one), so APIs that do sensitive things must ask AgentPass first, as the
  MediBot tools do before every action ([ADR 0007](docs/adr/0007-check-every-tool-call.md)).
- An agent acting as itself (`client_credentials`) never gets a risky scope or a scope that means a person.
- An agent's client is listed on the Apps page but can only be changed on the Agents page; the Apps API answers
  `409 agent_client`. App ids may not start with `agent-`.
- **Suspending is final for what the agent holds.** Tokens and waiting approvals from before never work again, also
  after the agent is activated: each carries the agent's number (claim `gen`), and suspending changes the number
  ([ADR 0008](docs/adr/0008-agent-generation.md)). The agent's users log in to it again. Suspending needs a reason,
  which is kept in the audit log.

**Agent consent** (FR-11): when a user logs in through an agent, the consent page asks "Allow MediBot to act for
you?" with the agent's owner, the scopes, the risky actions it will ask about each time (never allowed here), and a
duration: 1 hour (default), 1 day or 7 days. The consent is saved in `consents` with that end date, and never later
than the agent's own end date. A new consent replaces the open one. While a consent covers what is asked, the agent
gets a code without the page. Tokens from a consent never outlive it. Registering, suspending, activating, deleting
an agent, rotating its secret, and each Allow or Deny are written to `audit_events`.

**Token Exchange** (FR-12, RFC 8693): to act for Kasun, MediBot calls `/token` with its client credentials,
`grant_type` = `urn:ietf:params:oauth:grant-type:token-exchange`, and:

| Field | Value |
|---|---|
| `subject_token` | Kasun's access token, the one MediBot got when Kasun logged in to it (`subject_token_type` = `urn:ietf:params:oauth:token-type:access_token`) |
| `actor_token` | MediBot's own `client_credentials` token (`actor_token_type` the same) |
| `resource` | one of the agent's API resources; it becomes the new token's `aud` |
| `scope` | optional; without it, everything the next rule allows |

The new token holds only scopes that Kasun allowed (consent) **and** the admin allowed (the agent) **and** MediBot
asks for now. Asking for more is **refused, not trimmed**: a risky scope gets `invalid_scope` "use CIBA for
payments:write", a scope Kasun did not allow "Not allowed by the user's consent: medicine:order", and one the admin
has since taken from the agent "The agent may not have: …". The token has
`sub` = Kasun, `act` = `{"sub": "<agent client id>"}`, `cid` = the consent id, and lives at most 5 minutes
(`agentpass.delegated-token-ttl`) and never past the consent, the agent, or Kasun's own token. There is no refresh
token; MediBot exchanges again. Refusals: missing or wrong fields `invalid_request`, an API the agent may not use
`invalid_target`, a token that is not genuine, not this agent's, not a person's, already delegated or without a
consent in force `invalid_grant`, a suspended agent `invalid_client`. Each exchange is audited (`token.exchanged`),
and so is each refusal after the agent has authenticated (`token.exchange_denied`, result `denied`, with the reason).

**Try it end to end** with [`tests/scripts/delegation.py`](tests/scripts/delegation.py) (needs [uv](https://docs.astral.sh/uv/)):

```bash
uv run tests/scripts/delegation.py --client-id agent-medibot-xxxx --login-hint kasun@example.com
```

It prints a login URL. Open it, log in as the agent's user and allow it; the browser then lands on the redirect URI
(the page may not load, which is fine). Paste the whole address back: the script checks `state` and `iss`, swaps the
code for your token, gets MediBot's own token, exchanges both, checks the new token's signature against
`/jwks.json`, prints its header and claims, and ticks a checklist (`act` names the agent, `aud` is the resource,
scopes only what was asked, at most 5 minutes, no refresh token). It exits non-zero if any step or check fails.
Options: `--base` (default `http://localhost:8080`), `--redirect-uri`, `--scope`, `--resource`,
`--exchange-scope` (for example `doctors:read medicine:order` to see a refusal) and `--show-tokens` (raw tokens are
hidden by default). The secret can also come from `AGENTPASS_CLIENT_SECRET`, and the redirect URL from stdin.

It then goes on to the risky part (Milestone 3; `--skip-ciba` stops before it). The agent asks you to approve
"Pay LKR 2,500 to City Pharmacy" (`--binding-message`, `--ciba-scope`, default `payments:write`) and prints
"Approve on your phone now". It polls `/token` at the server's interval, waiting 5 s longer on `slow_down`, until
you approve on `/approve`. Then it checks the payment token: `act`, `aud`, exactly the approved scope,
`single_use: true`, and at most 5 minutes. With `--introspect-client-id medibot-mcp` (secret from
`AGENTPASS_INTROSPECT_SECRET`) it also introspects the token twice, to show "active" the first time and "inactive"
after. The audit log then holds, in order: `agent.registered` → `consent.granted` → `token.exchanged` →
`ciba.requested` → `ciba.approved` → `token.issued`.

**Revoking** (FR-11): Kasun sees every agent that may act for him on **Connected agents** (`/account/agents`, linked
from the account page) and can revoke one at any moment; admins can do the same on the console's **Consents** page.
Revoking ends the consent and every token that carries it (`cid`) at once: `/introspect` says `active: false` and
`/userinfo` answers 401 right away, not when the token expires, and the next exchange is refused. Redis keeps
`revoked-consent:<id>` (and a 30-second memo of open consents) so this costs no database query on every request;
the database still decides, so losing Redis data never brings a revoked consent back. A new consent that replaces
an old one, and deleting an agent, stop the old tokens the same way. Each revocation is audited (`consent.revoked`).

**CIBA: approving one risky action** (FR-13, OpenID CIBA, poll mode). Token Exchange never gives out a risky
scope such as `payments:write`; MediBot asks Kasun instead, and Kasun approves on his phone.

1. MediBot asks (client authentication as at `/token`):

   ```bash
   curl -u "$CLIENT_ID:$CLIENT_SECRET" http://localhost:8080/bc-authorize \
     -d login_hint=kasun@example.com -d scope=payments:write \
     --data-urlencode "binding_message=Pay LKR 2,500 to City Pharmacy"
   # {"auth_req_id":"...","expires_in":120,"interval":5}
   ```

   - `binding_message` is required: the exact words Kasun approves. At most 100 letters, digits, spaces and
     `. , : ; ! ? ' ( ) - / & % + # @`. Anything else (HTML, quotes, line breaks, invisible characters) is
     refused with `invalid_binding_message`, never cleaned up.
   - **Name the payment** (recommended, RFC 9396): `authorization_details` =
     `[{"type":"payment","order_id":"ord-7f3a","amount":2500,"currency":"LKR","payee":"City Pharmacy"}]`
     (exactly one object, these five fields, whole LKR up to 10,000,000, `payments:write` in `scope`). Then
     `binding_message` may be left out: AgentPass writes "Pay LKR 2,500 to City Pharmacy" from these values, and
     if one is sent it must be exactly that text (`invalid_binding_message` otherwise). Kasun sees the order, amount
     and payee on the approval page; the token carries them as the `authorization_details` claim and `/introspect`
     returns them, so the API that takes the money can refuse any other order, amount or payee. A bad value is
     `invalid_authorization_details`. Discovery lists `authorization_details_types_supported: ["payment"]`.
   - `resource` is optional when the agent has one API.
   - At least one scope must be risky (the rest is Token Exchange's job). Every scope must be allowed for the agent,
     and every non-risky one must be in Kasun's consent, which must be in force.
   - An unknown email and a user who never allowed this agent get the same `unknown_user_id`, so an agent cannot
     find out who has an account.
   - At most 5 requests wait per user. A request lives 2 minutes (`agentpass.ciba-request-ttl`).
2. Kasun opens **`/approve`** (linked from his account page). The list refreshes every 5 seconds. He taps the
   request and sees "MediBot (acting for you) asks: Pay LKR 2,500 to City Pharmacy", the permission and the time
   left.
   - **Approve** asks for his passkey every time (`/api/auth/passkey/confirm/*`). It offers only his own passkeys,
     never changes who is logged in, and is good for one approval within 5 minutes. An account without a passkey
     is told to add one.
   - **Deny** needs no passkey.
3. MediBot polls `/token` with `grant_type=urn:openid:params:grant-type:ciba` and `auth_req_id`:
   - `authorization_pending` while Kasun decides;
   - `slow_down` when it polls sooner than `interval` (which then grows by 5 s);
   - `access_denied` once after a Deny;
   - `expired_token` for an unknown, expired or already collected request.

   After Approve it gets the token **once**: `sub` = Kasun, `act` = MediBot, `aud` = the API, `cid` = the consent,
   only the approved scopes, for 5 minutes (`agentpass.ciba-token-ttl`), with no refresh or ID token. If the
   consent was revoked, or the agent stopped, after the approval, the answer is `access_denied`.
4. **One payment, once.** The token says `"single_use": true`. The first `/introspect` of it answers `active: true`
   (with `single_use: true`); every later one answers `active: false`. Redis keeps `used-jti:<jti>` (set only if
   absent, so two APIs asking at the same moment cannot both hear "active") until the token expires. An API that
   only checks the JWT locally cannot enforce this. The MediBot tools ask AgentPass right before they act
   (`POST /internal/api/tool-authorizations`), which uses the token up in the same way.

Redis keeps each request under the SHA-256 of its `auth_req_id`, so the ticket itself is never stored or logged.
The audit log gets `ciba.requested`, `ciba.request_denied`, `ciba.approved` and `ciba.denied`, each with the
exact message, and `token.issued` (grant type `ciba`).

**On a real phone:** passkeys need HTTPS, so open AgentPass through a tunnel (for example `cloudflared tunnel
--url http://localhost:8080`). Start the server with `AGENTPASS_ISSUER`, `AGENTPASS_WEBAUTHN_RP_ID` (the tunnel's
host name) and `AGENTPASS_WEBAUTHN_ORIGINS` set to the tunnel's URL, and add a passkey on the phone first.

**Phone notification (optional):** set `AGENTPASS_CIBA_NTFY_TOPIC` to a long random topic (letters, digits, `-`,
`_`) and subscribe to it in the [ntfy](https://ntfy.sh) app. Each new request then pushes "An AI agent is waiting
for your approval", with a tap-through link to `/approve`. ntfy.sh is public, so the push never carries the message,
the email or any name; those are shown only after you log in. `AGENTPASS_CIBA_NTFY_URL` points to a self-hosted
ntfy instead. It is sent in the background; if ntfy is down, only a warning is logged.

### Apps that register themselves (`POST /register`)

MCP clients and other apps can get a `client_id` without an admin (OAuth Dynamic Client Registration, RFC 7591;
FR-14). Discovery lists it as `registration_endpoint`.

```bash
curl -X POST http://localhost:8080/register -H "Content-Type: application/json" -d '{
  "client_name": "Desktop MCP client", "application_type": "native",
  "redirect_uris": ["http://127.0.0.1:9999/callback"], "token_endpoint_auth_method": "none",
  "scope": "openid email doctors:read"}'
# 201 {"client_id":"dyn-...","client_id_issued_at":...,"grant_types":["authorization_code"],...}
```

Nobody checked who registered, so a self-registered app gets less than one an admin adds:

- **Code flow only, always with PKCE.** `grant_types` may be `authorization_code` and `refresh_token`. Never
  `client_credentials`, Token Exchange or CIBA: there are no machine or agent identities without an admin.
  `token_endpoint_auth_method` is `none` (public, the usual choice for MCP clients), `client_secret_basic` or
  `client_secret_post` (the secret is shown once and stored only as a hash).
- **Low-risk scopes only:** `openid profile email doctors:read appointments:book` (default `openid`). Asking for
  anything else, such as `payments:write` or `records:read`, is refused with `invalid_client_metadata`.
- **Redirect URIs** follow the same rule as admin-added apps (`invalid_redirect_uri`): exact https URLs, or plain
  http only for `localhost`, `127.0.0.1` and `[::1]`. An `application_type` of `web` (the default) may not use
  loopback addresses; a desktop or CLI client registers as `native`.
- **The name is plain text** (at most 100 letters, digits, spaces and simple punctuation). The consent page shows a
  warning that the app registered itself and nobody checked who made it, and where it will send the user back.
- At most **10 registration requests per IP address per hour** (429 `rate_limited`). Unknown fields are ignored;
  `jwks`, `jwks_uri` and `software_statement` are refused.
- Admins see these apps on the **Apps** page with a "Self-registered" badge (filter: All / Added by an admin /
  Self-registered) and the address they came from, and can delete or edit them; they can never turn PKCE off. The
  app cannot update or delete itself (RFC 7592 is not offered). Each registration is audited (`client.registered`).

**Loopback redirect ports.** A desktop app listens on whatever port is free, so for a registered `http://127.0.0.1`
or `http://[::1]` redirect URI, `/authorize` accepts any port (OAuth 2.1, Section 8.4.2). Scheme, host, path and
query must still match exactly, and `/token` must name the very same URI. `localhost` and https URIs are always
compared letter by letter.

### Tokens for one API (`resource`, RFC 8707)

A token can be made for one API, and then works nowhere else (FR-14). The APIs are listed in `agentpass.resources`
(`application.yml`), each with its name and the scopes it accepts:

```yaml
agentpass:
  resources:
    - uri: https://mcp.medibot.local
      name: MediBot tools
      scopes: [doctors:read, appointments:book, medicine:order, payments:write, records:read]
```

- **`resource` on `/authorize`:**
  - the app names the API, which must be one of the list (`invalid_target`);
  - the consent page shows "… wants to use **MediBot tools** (https://mcp.medibot.local) to: …";
  - a scope the API doesn't accept is refused (`invalid_scope` "https://mcp.medibot.local does not accept: X"),
    never quietly dropped;
  - `openid`, `profile` and `email` are about the login, so they go into the ID token but never into a token for
    an API.
- **`/token`:**
  - the access token's `aud` is that API, and it holds only scopes the API accepts;
  - `resource` there may be left out, or must be the same API: asking for another one is `invalid_target`;
  - the refresh token remembers its API, so refreshed tokens are for it too;
  - `client_credentials` also takes `resource` (for an agent, only one of its own APIs).
- **Token Exchange and CIBA:** the agent's API must also be in the list, and their tokens hold only scopes that
  API accepts.
- **Agents never get an API token at login.** `/authorize` refuses `resource` from an AI agent (`invalid_target`).
  Otherwise its login token could call the tools as the user with no `act` claim, skipping delegation. Agents get
  API tokens through Token Exchange or CIBA only.
- An agent's APIs must be in the list when it is registered (the console offers them as checkboxes).
- Without `resource` nothing changes: the token is for the app (`aud` = its client id).
- Every API must accept only tokens whose `aud` is its own name. The MediBot MCP server does
  ([`medibot/mcp-server`](medibot/mcp-server)): it checks signature, `iss`, `aud`, `exp` and each tool's scope.

**Try it:** start the MCP server against your AgentPass
(`cd medibot/mcp-server && AUTHORIZATION_SERVER=http://localhost:8080 CLIENT_SECRET=medibot-mcp-secret uv run
python server.py`; see [its README](medibot/mcp-server/README.md) for `PATIENT_LINKS` and `pay`), then run
`uv run tests/scripts/delegation.py --client-id agent-medibot-xxxx --login-hint you@example.com --mcp-url
http://localhost:8000/mcp --skip-ciba`. With the delegated token it searches doctors, then books the first free
slot for you, with MediBot recorded as `booked_by`.

### MediBot agent

The demo chatbot ([`medibot/agent`](medibot/agent), setup in [its README](medibot/agent/README.md)). The user logs in to
MediBot through AgentPass (code + PKCE; the agent consent page the first time) and chats; Gemini, through LangGraph,
chooses the tools.

- **One small token per tool call.** MediBot exchanges the user's login token (with its own client-credentials token
  as the actor) for a token with only that tool's scope and `aud` = the tools API. Kept per scope until a minute
  before it expires; a 401 is retried once with a fresh token, a 403 never.
- **Payments need the phone.** The AI only names an order; the amount and payee come from the tool server's own
  answer, the approval message (`Pay LKR 1,450 to medibot-pharmacy`) is built from them, and `pay` runs with the
  one-time CIBA token after the user approves.
- **Tokens stay on the server**, never in the browser, the AI's context or the logs. The login lasts 15 minutes
  (agents get no refresh token); then MediBot logs in again, silently while the consent is in force.

```bash
cd medibot/agent && cp .env.example .env   # fill in the Gemini key and the agent's id and secret
uv run python medibot.py                    # http://localhost:3001
```

### Demo set-up and the end-to-end test

The audit log can never be deleted, so a demo starts from a fresh database; `scripts/seed_demo.py` then creates
Kasun and Nimal, an admin, a developer and an auditor (with 2-step login, for the console), the MediBot agent and a policy
"A person approves every booking" (switched off) through AgentPass's own APIs, and writes MediBot's `.env` and the tool server's `PATIENT_LINKS`. The full 3-minute run is in
[docs/demo](docs/demo/README.md).

```bash
docker compose -f deploy/docker-compose.yml down -v && docker compose -f deploy/docker-compose.yml up -d
cd server && ./mvnw spring-boot:run "-Dspring-boot.run.profiles=dev,e2e"   # e2e only for the test below
uv run python scripts/seed_demo.py                                       # from the repo root
. scripts/demo-env.ps1; cd medibot/mcp-server; uv run python server.py   # PowerShell
uv run pytest tests/e2e                                                  # from the repo root
```

`tests/e2e` plays Kasun and MediBot with no person and no AI: login and consent through the JSON API, booking,
ordering, the payment approval (`POST /api/approvals/{id}`) and payment, the trick request (a 403 from the tool
server) and the audit log. The **`e2e` profile** is what lets it approve without a passkey: it refuses to start
unless the issuer is `localhost` or `127.0.0.1`, logs a warning, and audits each such approval with
`method: "none (e2e profile)"`. Never use it anywhere else.

### Audit log

Every security event is one row in `audit_events` (FR-15): time, event, user, agent, client, scopes, IP, result
(`success`, `failure`, `denied`, `blocked`) and a few details. The table is **append-only**: a database trigger
refuses `UPDATE`, `DELETE` and `TRUNCATE`.

| Area | Events |
|---|---|
| New accounts | `user.registered`, `user.signup_rate_limited` (blocked) |
| Logging in | `login.success`, `login.failure` (reason: bad_password, bad_code, bad_passkey, disabled, unknown_account), `login.rate_limited` (blocked), `passkey.registered`, `passkey.deleted`, `totp.enabled`, `totp.disabled` |
| Tokens | `token.issued` (grant type), `token.revoked`, `refresh_token.reuse_detected` (blocked) |
| Policies | `policy.created`, `.changed`, `.retired`, with everything the policy said before and after |
| Agents | `agent.registered`, `.suspended` (with the reason), `.activated`, `.secret_rotated`, `.deleted`, `.limit_changed`, `.limit_reached` (blocked, once a minute), `consent.granted`, `.denied`, `.revoked`, `token.exchanged`, `token.exchange_denied` (denied) |
| Tool servers | `mcp.access_granted`: a call that was allowed, with `tool` and `reported_by`; `mcp.access_denied` (denied): a refused one, with `tool`, `reason` (such as `not_own_record`, `insufficient_scope`, `policy_time_window`), `policy_id` and `reported_by`; `mcp.approval_required`: it waits for a person |
| Admins | `admin.client_created`, `_updated`, `_secret_rotated`, `_deleted`, `admin.user_disabled`, `_enabled`, `_deleted`, `admin.totp_reset`, `admin.roles_changed` (with `admin_id`) |

- **Never in the log:** passwords, codes, tokens, client secrets or their hashes, TOTP secrets, cookies, request
  bodies. Each event type has a fixed list of detail keys and anything else is refused. A failed login for an
  unknown email does not store the email.
- A successful event is written in the same transaction as the action, so both happen or neither does. A failure,
  denial or block is written in **a transaction of its own**, so the attempt stays recorded even if the work around
  it rolls back.
- The IP is the client's address: the connection's own, or behind a proxy listed in `AGENTPASS_TRUSTED_PROXIES`,
  the address that proxy reports (see "Behind a reverse proxy").

**Reports from APIs:** `POST /audit/events` lets a trusted API (`agentpass.introspection-clients`, with its client
secret over HTTP Basic) record a call it allowed or refused by itself, such as the MediBot tool server refusing Kasun's agent
Nimal's record. Body: `{"type": "mcp.access_denied", "user", "agent", "client", "tool", "reason", "scope"}`. Only
`mcp.access_granted` (stored as **success**, no `reason`) and `mcp.access_denied` (stored as **denied**) may be
reported; the result is AgentPass's choice, never the caller's, and the reporting API is stored as `reported_by`. What
AgentPass itself decided about a tool is already in the log. Every field has a fixed shape (a 400 names the bad field and never echoes it). Any other client
gets 401 or 403. The answer is 204.

**Request id:** every answer carries `X-Correlation-Id`, made by AgentPass (an id sent by the caller is ignored). The
same id is in the audit row (`correlation_id`) and in each log line (`request=`), so one row leads to its log lines.

**Audit page** (console, `/audit`): filter by event, user (search by email), agent, time window and result. Every
filter is in the URL, so a view can be bookmarked or shared. Denied and blocked rows are red, failures amber, each
with a word badge as well. "Details" opens a side panel with every field (Escape closes it), with "Only this user"
and "Only this agent" shortcuts. **Auto-refresh** asks again 5 seconds after each answer, waits while the tab is
hidden, and shows when it last updated. The API is `GET /admin/api/audit?id&type&userId&agentId&from&to&result&page&size`
(ISO-8601 times, both ends included; newest first; at most 100 per page; a filter that does not parse is a 400 with
field errors) and `GET /admin/api/audit/options` for the event types and results.

### Monitoring

![Grafana dashboard during a k6 load test](docs/images/grafana.png)

**Health and metrics have their own port**, `MANAGEMENT_PORT` (default **9091**), which is never published to the
internet (in Kubernetes it is not in the Service; probes and Prometheus reach it inside the cluster). The public port
does not serve `/actuator` at all:

```powershell
curl http://localhost:9091/actuator/health          # {"status":"UP",...}
curl http://localhost:9091/actuator/prometheus      # metrics, no login (internal port only)
curl -i http://localhost:8091/actuator/prometheus   # 404 on the public port
```

AgentPass's own counters, counted from the audit log (so the two never disagree; a rolled-back action is not
counted):

| Metric | Labels |
|---|---|
| `agentpass_tokens_issued_total` | `grant_type`: authorization_code, refresh_token, client_credentials, ciba, token_exchange |
| `agentpass_login_failures_total` | `method` (password, passkey, totp), `reason` (bad_password, bad_passkey, bad_code, unknown_account, disabled, rate_limited) |
| `agentpass_ciba_decisions_total` | `decision`: approved, denied |

Time per endpoint comes from Spring Boot (`http_server_requests_seconds`, with buckets for p99). Label values come
from fixed lists only, so no email or other input ever becomes a label.

**Prometheus, Grafana and Tempo** (all bound to this computer only):

```powershell
docker compose -f deploy/docker-compose.yml --profile monitoring up -d
# AgentPass's management port is not 9091? $env:AGENTPASS_METRICS_TARGET = 'host.docker.internal:<port>' first.
```

- Grafana: http://localhost:3002, dashboard **AgentPass** (tokens per second by grant, p99 per endpoint, login
  failures, CIBA approved vs denied, requests per second). It is loaded from `deploy/grafana/dashboard.json` at start
  (provisioning); to change it, edit that file. Port 3002, because the MediBot agent uses 3001.
- Prometheus: http://localhost:9090 (Status → Targets: `agentpass` must be UP).

**Traces** (one per request, with its SQL and Redis calls) come from the OpenTelemetry Java agent, no code needed:

```powershell
powershell -ExecutionPolicy Bypass -File scripts/get-otel-agent.ps1   # once: tools/opentelemetry-javaagent.jar, SHA-256 checked
$env:OTEL_SERVICE_NAME = 'agentpass'
$env:OTEL_EXPORTER_OTLP_ENDPOINT = 'http://localhost:4318'
$env:OTEL_EXPORTER_OTLP_PROTOCOL = 'http/protobuf'
$env:OTEL_METRICS_EXPORTER = 'none'   # metrics stay on Prometheus
$env:OTEL_LOGS_EXPORTER = 'none'      # Tempo stores traces only
java -javaagent:tools/opentelemetry-javaagent.jar -jar server/target/agentpass-0.1.0-SNAPSHOT.jar
```

In Grafana: Explore → Tempo → Search, service `agentpass`. With the agent, each log line starts with
`trace=<id>`: paste the id into Tempo to see that request. SQL in traces has its values replaced by `?`.

Live check: run `k6 run tests/k6/token.js` (with `BASE_URL`) and watch the panels move.

## Standards

OAuth 2.1, OpenID Connect Core and Discovery, PKCE (RFC 7636), JWT access tokens (RFC 9068), JWKS (RFC 7517),
Token Revocation (RFC 7009), Introspection (RFC 7662), Dynamic Client Registration (RFC 7591), Server Metadata
(RFC 8414), Token Exchange (RFC 8693), Protected Resource Metadata (RFC 9728), OpenID CIBA, WebAuthn, TOTP (RFC 6238).

## License

[Apache License 2.0](LICENSE)
