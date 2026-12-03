# Notes

## Week 1 (8–15 Nov 2026): Milestone 1, a real app logs in

- Learned: the order of checks is the security. `/authorize` must trust `client_id` and the exact `redirect_uri` before it ever redirects, and `/token` must authenticate the client before it uses up the one-time code.
- Learned: PKCE, `state` and one-time codes each stop a different attack (stolen code, forged callback, replayed code); the demo client needs all three, and keeps the verifier on its server, not in its cookie.
- Learned: the stamp analogy is real. ES256 private key encrypted with AES-GCM (bound to its `kid`), only public keys at `/jwks.json`, and the app verifies `alg`, `iss`, `aud`, `exp` and `typ` itself.
- Hard: small encoding details. A `state` like `{x}` broke URI templates, Basic credentials must be URL-decoded, and an unset env var reaches Spring as the literal `${...}` text.
- Hard: tooling surprises. Spring Boot 4 brings Jackson 3, Docker Compose `:?` checks every service, and GitHub Desktop stashes open work when switching branches.

## Week 2 (16–22 Nov 2026): a complete OpenID Connect server

- Learned: a standard library is the honest test. Authlib logged in with nothing but the discovery URL; it checks the ID token, the nonce and the RFC 9207 `iss`, so listing a feature in discovery is a promise.
- Learned: an ID token and an access token must never be swappable: `typ: JWT` versus `typ: at+jwt`, and the one shared verifier accepts only the second.
- Learned: refresh tokens are vouchers. Rotation plus reuse detection turns a stolen token into a cancelled family, and the refusal must be a return value: a thrown exception would roll back the revocation.
- Hard: a JWT cannot be cancelled by itself. `/revoke` puts its `jti` on a Redis deny-list until it would expire; access tokens issued before a refresh family was revoked still live up to 15 minutes.
- Hard: details that only real tests catch: `CHAR(64)` versus `varchar` in schema validation, scope order lost in a `Set`, and an empty request body answered in Spring's format instead of OAuth's.

## Week 3 (23–29 Nov 2026): two-step login, the Admin API and the console

- Learned: a second factor is only as strong as its weakest path. Codes are rate limited, a used code is remembered so it cannot be replayed, and the Admin API asks for a passkey or password + code (`strong_login_required`), never a password alone.
- Learned: admin changes must reach logins that already exist. Disabling an account ends its sessions, revokes its refresh tokens and makes `/userinfo` and `/introspect` refuse its tokens; removing a scope from an app counts at the next refresh.
- Learned: a secret is shown once and then only its hash exists. The console keeps it in page memory, never in the URL, storage or history.
- Hard: the OpenID conformance suite needs HTTPS and a client without PKCE. A Caddy TLS proxy gave it HTTPS; a per-app "Require PKCE" switch (confidential apps only, and then `openid` + `nonce` are required) kept every other app safe.
- Hard: accessible forms are many small details: focus on the first wrong field, errors tied to their fields, and focus back on the right button after a dialog closes.

## Week 4 (30 Nov–6 Dec 2026): AI agents act for people

- Learned: an agent is a client with an owner, an end date and risky scopes. Its delegated token says both who (`sub`) and who acts (`act`), and holds only consent ∩ agent allowed ∩ asked; a risky scope always goes to CIBA.
- Learned: refuse, never trim. Quietly narrowing a request for a scope the user did not allow hides bugs and probing; a refusal with a clear `invalid_scope` and a red audit row shows both.
- Learned: a JWT can be stopped early if it names its consent (`cid`): introspection checks a Redis mark first and the database decides, so losing Redis data never brings a revoked consent back.
- Hard: the Redis mark must be set only after the database commits (`afterCommit`); otherwise a rolled-back revocation would still stop tokens, or a committed one might not.
- Hard: Token Exchange has many ways to be wrong (an actor token of another agent, a subject token given to another client, an already delegated token). Each needed its own test and its own reason in the log.

## Week 5 (7–13 Dec 2026): the audit trail and risky actions

- Learned: an audit row for a failure must be written in its own transaction. Otherwise the rollback of the work it
  describes takes the evidence with it.
- Learned: CIBA is two users of one ticket. The agent polls with a bearer secret (only its hash is stored); the
  person decides on a page that never sees that secret. Lua scripts keep "approve", "deny", "poll" and "collect"
  from ever interleaving.
- Learned: "approve with a fresh passkey" must not reuse login. A login can switch the session to whoever's passkey
  answered; a confirmation offers only this user's passkeys and is used up by one approval.
- Hard: a single-use token only works where someone counts its uses. A JWT checked offline cannot know it was used,
  so the first `/introspect` records it, and payment APIs must introspect.
- Hard: tests that need Docker cannot run when Docker is off. Code that "compiles and looks right" is not tested
  code; the CIBA tests were only proven on the catch-up day.

## What MCP asks of an authorization server (spec 2026-07-28)

- OAuth 2.1 for public and confidential clients (done), and one of RFC 8414 metadata or OpenID Connect discovery
  (both served). RFC 9207 `iss` in every authorization response (done) and
  `authorization_response_iss_parameter_supported: true` (done).
- Client registration, in the client's order of preference: pre-registered, then **Client ID Metadata Documents**
  (SHOULD: the `client_id` is an https URL the server fetches, checks and caches; advertised as
  `client_id_metadata_document_supported`), then **Dynamic Client Registration** (MAY, deprecated but kept for at
  least a year; `registration_endpoint`). Clients must send `application_type` (`native` for desktop and CLI).
- PKCE S256 always (done). Loopback redirect URIs with any port (done, OAuth 2.1 Section 8.4.2).
- Resource indicators (RFC 8707): MCP clients send `resource` on `/authorize` and `/token`, and the token must be
  addressed to that MCP server (`aud`), which must refuse tokens meant for anyone else.
- MCP servers publish RFC 9728 protected resource metadata, answer 401 with `WWW-Authenticate: Bearer
  resource_metadata=...`, and 403 `insufficient_scope` with the scopes needed (step-up).
- Still missing in AgentPass: **Client ID Metadata Documents** (outbound fetches need SSRF guards, size and time
  limits, and caching). `resource` in the authorization code flow was added on Day 38.

## Week 6 so far (14–17 Dec 2026): tokens bound to one API, and the MediBot tool server

- Learned: `aud` is what makes a stolen token useless elsewhere. With `resource` (RFC 8707) every token names one
  API, holds only that API's scopes, and every API refuses tokens that do not name it.
- Learned: a new feature can open a side door. Letting an agent ask for an API token at login would have given it a
  token for the tools with no `act` claim, skipping delegation; `/authorize` refuses `resource` for agents.
- Learned: in MCP SDK 2 `FastMCP` is `MCPServer`. Its bearer middleware and `get_access_token()` were reused, but the
  401/403 answers are our own, so the 401 can point at where the server really runs (`PUBLIC_URL`) while `aud`
  keeps its stable name (`RESOURCE`).
- Hard: a resource server must check the scope of the tool being called, which is inside the JSON-RPC body. The gate
  reads the body, checks every `tools/call` (a batch cannot hide one), then hands the same bytes on; each tool checks
  again.
- Hard: a key cache must not become an amplifier. Random key ids could make the server download AgentPass's keys on
  every request; an unknown id now refreshes at most once a minute, and a failed download refuses tokens rather than
  letting them in.

## Week 6, end (18–20 Dec 2026): the last tools, blocked calls in the audit log, attack tests

- Learned: never trust an id the AI sends. `get_patient_record(patient_id)` compares it with the token's `sub` before
  any lookup. Every other id gets the same 403, so the answer does not even say whose records exist.
- Learned: the order of checks matters when a check uses something up. Asking `/introspect` spends the one-time
  payment approval, so `pay` checks the order, amount and payee first; a typo by the AI does not cost the person
  their approval.
- Learned: an introspection answer must be compared, not just read. `active: true` about another token, another API
  or another person must never approve a payment, so `sub`, `jti`, `client_id`, `act`, `aud`, `iss` and `scope` are
  all checked.
- Hard: reporting refusals must not become a weakness of its own. Reports go out after the answer, never raise, at
  most 8 at a time and 5 per request; `POST /audit/events` accepts one event type, always writes it as denied, and
  stores which API reported it.
- Open: the token does not carry the approved amount. RFC 9396 `authorization_details` would bind amount and payee to
  the CIBA approval itself.

## Week 7 so far (21–23 Dec 2026): the MediBot agent

- Learned: the plan's steps must meet the server's rules. AgentPass refuses `resource` from an agent at `/authorize`,
  and Token Exchange only gives scopes the user allowed, so the login asks for the tool scopes and no `resource`.
  Agents get no refresh token, so the login lasts 15 minutes and MediBot logs in again, silently while the consent
  holds.
- Learned: the AI must never decide what is paid. It only names an order; amount and payee come from the tool
  server's own answer, and the phone message is built from them. The raw `pay` tool is hidden from the AI.
- Learned: one small token per tool call fits in one place, an interceptor around every MCP call: pick the scope,
  attach that token, retry once on 401 with a fresh one, never retry a 403.
- Hard: library details only a real server shows. A tool returning a plain `dict` sends JSON text without
  `structuredContent`, so orders were not remembered until a test against the real MCP server caught it; and a 401
  from the MCP client arrives wrapped in an exception group.
- Hard: a test harness can fake a bug. The real tool server seemed to hang after a few calls; it was blocked writing
  logs into a pipe nobody read. Server output now goes to a file in such checks.


## Review of Days 1–40 (2 Dec 2026): four holes closed

- Learned: behind a proxy every client looks like the proxy. Tomcat's RemoteIpValve believes `X-Forwarded-For` only
  from `AGENTPASS_TRUSTED_PROXIES`; Spring Boot's own default trusts every private address, which inside a cluster
  means anyone.
- Learned: a JWT can be stopped early only if something remembers its `jti`. Each refresh token row now remembers its
  access token, so ending a family (reuse, `/revoke`, a disabled user, a reused login code) stops those access tokens
  too, written to Redis only after the database commits.
- Learned: an approval is only as good as what it binds. The words "Pay LKR 2,500 to City Pharmacy" were text nobody
  could check; with RFC 9396 `authorization_details` the order, amount and payee are signed into the token.
- Done in the Days 41–43 check: the MediBot agent sends `authorization_details` on `/bc-authorize`, and the tool
  server's `pay` refuses any other order, amount, payee or currency, checked before the one-time approval is spent.
  An approval for one order can no longer pay another, not even one with the same amount.
- Days 44–46 check: the MediBot agent was right step by step; one hole closed. Any visitor's `/login` made a session,
  and a full store evicted the oldest, logged in or not, so a `/login` loop could log everybody out. Sessions that
  never logged in are now capped (1000), end sooner (10 minutes) and always go first; pending logins are capped and
  `/login` is limited to 20 a minute per address.

## Days 47–50 (24–27 Dec 2026): the full demo and OpenID fixes

- Learned: a security check that tests must skip belongs behind an interface with two implementations, not an
  `if`. The `e2e` profile swaps in an approval check that needs no passkey, and it guards itself: it will not start
  with an issuer off this computer, and it writes its own name into the audit log.
- Learned: `prompt=login` and `max_age` loop for ever if done naively. After the new login the browser comes back
  with the same request, which asks for a new login again. The fix is to remember when the server asked
  (`LOGIN_REQUESTED_AT`) and accept a login made after that, once.
- Learned: a query string written with `+` for spaces is read differently by different readers, so `%20` is used.
  The test for `POST /authorize` caught it.
- The dry run of the demo found 12 problems, listed with their fixes in `docs/demo/issues.md`. The biggest were the
  demo script not matching the demo data, and no repeatable set-up (now `scripts/seed_demo.py`).
- Still by hand: three timed rehearsals with the phone and the real AI (Milestone 4), and conformance run 2.
