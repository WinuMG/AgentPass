# 01 — System audit

**Purpose.** A hardening pass on the finished AgentPass system before hand-over: find real defects, fix them in the
code, prove nothing broke, and measure performance before and after. Not a redesign: the modular monolith, the
custom OAuth 2.1 / OpenID Connect implementation and the technology stack are unchanged.

**Branch.** `fix/system-hardening`, created from `main` at commit `76677e6`. All changes are staged, not committed.

## What was inspected

| Area | What was read or run |
|---|---|
| Requirements | `AgentPass_Project_Documentation.pdf` (section 3.2, non-functional requirements), `AgentPass_Work_Plan.pdf` |
| Design docs | `docs/architecture.md`, `docs/threat-model.md`, `docs/adr/*`, `tests/k6`, `tests/conformance`, `tests/security` |
| Server (Java 21, Spring Boot 4.1) | The controllers in `oauth`, `oidc`, `ciba`, `delegation`, `admin`, `authn` (+ `passkey`, `totp`), `consents`, `audit`, `keys`, `agents`; their services, caches, Redis scripts and SQL |
| Database | Flyway migrations V1–V13, the repository queries on refresh tokens, consents and agents, query plans on a 500,000-row data set |
| Redis | Key names and lifetimes, Lua scripts (CIBA, counters), deny-lists, one-time markers |
| Frontends | `server/src/main/frontend` (user pages) and `console` (admin), both React + TypeScript |
| Python | `medibot/agent` (LangGraph agent), `medibot/mcp-server` (tools API), `tests/demo-client` |
| Deployment | `deploy/docker-compose.yml`, `deploy/helm/agentpass`, `server/Dockerfile`, `.github/workflows/ci.yml` |
| Tests | 812 Java tests, 113 + 73 Vitest tests, 123 + 150 + 30 pytest tests (baseline) |

Note: the brief mentions `docs/knowledge/12-quality-findings.md`. That file does not exist on any branch of this
repository, so its list of earlier findings (brief, section 14) was used as a checklist and each item was checked
against the code. Results are in the table at the end.

## How each area was checked

1. **Baseline first** (before any change): full `mvnw verify` (tests, JaCoCo, Checkstyle, SpotBugs), both frontends
   (`lint`, `test`, `build`, `npm audit`), all Python suites with `ruff`, the security scripts, and k6 load tests
   against a packaged jar (08, 09).
2. **Endpoint by endpoint**: authentication, authorization, input validation and error answers of each endpoint,
   against OWASP Top 10, OWASP API Top 10 and the OAuth 2.0 Security BCP (RFC 9700).
3. **Every finding confirmed** by code reading plus a test, a query plan, a profile or a measurement before it was
   fixed. Suspected issues that did not hold up are listed as *false positive*.
4. **Fix + regression test** for each confirmed issue; full suites re-run after each group of changes.
5. **Same benchmark, same machine** after the changes (09).

## Summary of results

| Severity | Confirmed | Fixed | Not fixed (status) |
|---|---|---|---|
| Critical | 0 | 0 | — |
| High | 4 | 4 | — |
| Medium | 7 | 7 | — |
| Low | 8 | 6 | 2 (SEC-09 requires approval; CQ-04 accepted limitation) |
| **Total** | **19** | **17** | **2** |

Also recorded: 2 problems that sharing sessions would have created and that were prevented in the same change (SEC-03,
SEC-05), 6 informational items (accepted limitations, items needing the owner's approval, one unexplained
local observation; all in 10), 3 suspected issues that turned out to be false positives or already handled
(SEC-10, SEC-11, SEC-12), and 2 defects in this review's own new code, caught by the full test run (REL-06) and by
the final code review (the first version of SEC-07), both fixed before hand-over.

Detailed lists: security (02), performance (03), reliability and scalability (04), code quality (05).

## Earlier findings re-checked (brief, section 14)

| Earlier finding | Result | Where |
|---|---|---|
| Invalid Helm issuer configuration | Confirmed and fixed | SEC-01 |
| In-memory sessions with several copies | Confirmed and fixed | REL-01 |
| Missing WebAuthn deployment configuration | Confirmed and fixed | SEC-02 |
| Insecure deployment defaults | Confirmed and fixed | SEC-04 |
| No `/token` rate limiting | Partly: wrong app secrets are now limited (SEC-07); a request-rate limit belongs at the ingress (accepted, threat model) | SEC-07 |
| Cache consistency between copies | Confirmed and fixed | SEC-06, REL-06 |
| Delayed JWT revocation | Already handled for AgentPass's own endpoints and `/introspect` (deny-list); APIs that only check signatures accept a token until it expires (≤ 15 min, agents ≤ 5) — documented accepted risk | Threat model |
| Hard-coded scope configuration | Partly. Which API takes which scopes is configured (`agentpass.resources`), but the list of known scopes and their consent-page text is in code (`oauth/ScopeDescriptions`) and the configuration is checked against it, so a new scope needs a code change and a release. Making it configurable adds a configuration contract: requires approval | 10 |
| Authentication weaknesses | SEC-07 (low); none found that allow a login or token without valid credentials | 02 |
| Unbounded database growth | Refresh tokens: fixed (REL-04). Audit log: requires approval (REL-07) | 04 |
| Refresh-token transaction correctness | Already correct (row lock + reuse detection); concurrency test exists | `RefreshTokenTest` |
| Virtual-thread pinning | Confirmed in `PublicKeySource` and fixed | REL-05 |
| Passkey confirmation handling | Was correct on one server; made single-use across copies as well | SEC-03 |
| Circular package dependencies | Confirmed; accepted limitation | CQ-04 |
| Dead or unused code | One method removed | CQ-01 |
| Audit logging inconsistencies | Console lacked labels for 2 existing event types; added | CQ-07 |
| Documentation inconsistencies | `docs/architecture.md` said sessions were in Redis (they were not); now true. Threat model and README updated | — |
| Unverified performance target | Measured before and after | 03, 09 |
| Unverified protocol conformance | Not run in this review (needs the OpenID suite and manual steps) | 07 |
