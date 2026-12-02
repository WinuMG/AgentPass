# AgentPass: check and fix prompt for Days 1 to 40 (2 December 2026)

Copy everything below the line into a new Claude Code session. Run Part A first; then do Part B one item at a time.

---

You are the senior software architect and security engineer on **AgentPass**, an OAuth 2.1 / OpenID Connect
identity server for humans and AI agents (Java 21 + Spring Boot 4, PostgreSQL, Redis; React + TypeScript user pages
and admin console; Python MediBot MCP server and agent). The build follows `AgentPass_Work_Plan.pdf` (64 days) and
`AgentPass_Project_Documentation.pdf` (requirements FR-01 to FR-18, security checklist in Section 11.3).

**Scope: Days 1 to 40 of the work plan only** (Week 0 to Day 40, "Tool server: check every token + the first two
tools"). Days 41 to 64 will be built later: do not build, change or judge anything that belongs to them (pay /
order / record tools, MediBot agent, e2e test, seed script, conformance fixes, key rotation, k6, monitoring,
Dockerfiles, Helm, client documents). If a fix would need Day 41+ work, write it down as "later" and stop there.

## Ground rules

1. **Never commit, push, merge or tag.** Work on a branch `fix/days-01-40-review` from `main`, and **stage** the
   changes. I review and commit myself in GitHub Desktop.
2. **Evidence first.** Every finding needs proof: a file and line, a failing test, or a command and its output. If
   you are not sure, ask me instead of guessing. Do not report style opinions as bugs.
3. **Test-first for every fix:** a test that fails before and passes after, in the existing style (Testcontainers
   integration tests, `MutableClock`, `SoftwareAuthenticator`, Vitest + Testing Library, pytest).
4. **Keep the project's rules:** refuse, never trim; the same answer for "unknown" and "wrong" (no enumeration);
   refusals returned as values (sealed result types), never thrown inside a transaction that must keep a
   revocation; success audit rows in the caller's transaction, failures in their own; never log tokens, codes,
   secrets, or emails of unknown accounts; Redis is a cache or short-lived store, the database decides; fail closed.
5. **UI is React + TypeScript, never Thymeleaf** (ADR 0003); a new page route goes in both `SpaPages.ROUTES` and
   `src/routes.ts`; a new endpoint is opened in `SecurityConfig` and, if it is an OAuth endpoint, listed in
   `ServerMetadata`. Never edit an old Flyway migration: add `V12__...`.
6. **Checks that must be green before you stop** (show me the summary lines):
   - `cd server && mvnw.cmd -B verify "-Dskip.installnodenpm" "-Dskip.npm"` with
     `JAVA_HOME=C:\Program Files\Eclipse Adoptium\jdk-21.0.13.9-hotspot` (the user-level JAVA_HOME is broken).
     Docker must be running.
   - `npm run lint && npm test && npx tsc -b` in `server/src/main/frontend` and in `console`.
   - `uv run ruff check . && uv run pytest -q` in `medibot/mcp-server` and `tests/demo-client`;
     `uvx ruff check .` in `tests/scripts`.
7. Update the documents you touch (README, `docs/architecture.md`, `docs/threat-model.md`, `docs/notes.md`) so they
   say what the code really does.

Baseline on 2 December 2026, before any change: all of the above pass (672 Java tests, line coverage 93.6%,
SpotBugs 0; 103 user-page tests; 73 console tests; 126 MCP server tests; 30 demo-client tests).

## Part A: check every day from 1 to 40 (report only, change nothing)

Read each day in `AgentPass_Work_Plan.pdf` and check **every numbered step** and **every "Check that it works"
item** against the code. Adapt where the plan is outdated (Thymeleaf became React; file or path names that differ
but do the same job, such as `/oauth/error` instead of `/oauth-error`, are fine: say so once).

Produce one table, one row per day: `Day | Requirement | Status (Done / Partial / Missing / Manual) | Evidence
(file:line or test name) | What is missing`. "Manual" means a check only a person can do (browser, phone,
GitHub board); say exactly what I must do.

Pay special attention to these points (each was flagged in an earlier review but not yet proven; confirm or
reject each with evidence):

- **Day 6:** is there a test that `/jwks.json` never contains the private part `d`?
- **Day 7:** does every `/token` answer, including errors, carry `Cache-Control: no-store`? Is there a test?
- **Day 22:** `tests/conformance/run-1/` holds only `config.example.json`: the first conformance run's results and
  the GitHub issue list are missing. This is a manual step for me: write the exact steps (the setup in
  `tests/conformance/README.md`) and the file names to save.
- **Day 36:** `tests/scripts/delegation.py` was to be extended with CIBA (call `/bc-authorize`, print "Approve on
  your phone now", poll `/token` every 5 seconds, print the payment token). It appears not to be done.
- **Day 36:** the audit page should show, in order, `agent.registered`, `consent.granted`, `token.exchanged`,
  `ciba.requested`, `ciba.approved`, `token.issued`. Is there a test that the whole story is in the audit log?
- **Day 38:** is `resource` accepted on `/authorize`, on `/token` for **every** grant (authorization_code,
  refresh_token, client_credentials, token exchange, CIBA) and refused with `invalid_target` when unknown? Are the
  scopes limited to what that API accepts? Is "a token for API A is refused by API B" tested?
- **Days 39 to 40:** MCP server: settings from the environment, `data.py`, streamable HTTP on port 8000,
  `/.well-known/oauth-protected-resource`, 401 with `WWW-Authenticate: Bearer resource_metadata=...`, the token check
  in `auth.py` (ES256 only, iss, aud, exp, typ), 403 `insufficient_scope` per tool, `search_doctors`, and
  `book_appointment` with `patient` = token `sub` and `booked_by` = `act.sub`.
- **Security checklist (documentation 11.3):** for each of the 8 items, name the test that proves it.

Then **stop**, show me the table and the list of gaps, and wait.

## Part B: fix the problems in Days 1 to 40 (after I say go)

Fix the gaps from Part A first (for example the Day 36 CIBA step in `delegation.py`, and any missing test). Then
these security problems, found in code built during Days 1 to 40. Verify each one before fixing it.

1. **Reverse proxy: every client looks like the proxy (Day 3 rate limiting, Day 30 audit IP, Day 37 `/register`
   limit).** All of them use `request.getRemoteAddr()`. Behind nginx or a Kubernetes ingress, one attacker's 20
   failed logins would block login for *everyone*, and the audit log would lose the real addresses.
   Fix: a setting `agentpass.trusted-proxies` (empty by default). Only when the direct peer is in that list, take
   the client address from `X-Forwarded-For` (the right-most address that is not a trusted proxy); never trust the
   header from anyone else. Tests: a spoofed header from an untrusted peer is ignored; through a trusted proxy the
   real client address is counted and audited. Remove the TODO in `AuditService` and the known gap in
   `docs/threat-model.md`.

2. **A reused authorization code does not revoke what it issued (Day 7, TODO in `TokenController`).** RFC 6749
   Section 4.1.2 says the server SHOULD revoke the tokens issued from a code that is used twice.
   Fix: when a code is consumed, keep a "used" marker in Redis for the rest of the code's lifetime, holding the
   refresh family id and the access token `jti` it produced. A second use is refused, revokes that family and
   deny-lists that `jti`, and is audited. Test: the second use of a code also kills the refresh token and the
   access token from the first use.

3. **Revoking a refresh family leaves its access tokens alive for up to 15 minutes (Days 12 and 14, known gap in
   the threat model).** Record the access token `jti` and expiry issued with each refresh family row (new
   migration), and deny-list them whenever the family is revoked: reuse detection, `/revoke`, a disabled user,
   a revoked consent. Test each path, then remove the gap from the threat model.

4. **A CIBA approval is not tied to the action that was approved (Days 32 to 35).** The user approves the text
   "Pay LKR 2,500 to City Pharmacy", but the issued token only says `payments:write` and `single_use`, so the
   approval says nothing an API can compare against.
   Fix on the AgentPass side with Rich Authorization Requests (RFC 9396): `/bc-authorize` accepts an optional
   `authorization_details` (type `payment`: `order_id`, `amount`, `currency` LKR, `payee`) with a strict shape and
   length limits; when present, the binding message must say exactly that amount and payee; the details are kept
   in the CIBA ticket, shown on the approval page (`ApproveDetailPage`), put in the issued token as an
   `authorization_details` claim and returned by `/introspect`; discovery lists
   `authorization_details_types_supported`. Tests on the server and the approval page. Comparing these details in
   the MCP `pay` tool belongs to Day 41: write it down as "later", do not change `pay`.

5. **Anything else Part A found** that is a bug or a security weakness in Days 1 to 40: show me the evidence and
   your proposed fix first, then fix it after I agree.

After each item: run all the checks in rule 6, list the changed files, explain in simple words what was wrong and
why the fix works (I am learning), suggest a commit message, and **stop and wait for me**.
