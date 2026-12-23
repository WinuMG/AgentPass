# 08 — Test and regression results

All results below were produced on the review machine (03). The Java build ran in a separate git worktree with the
branch's changes copied in, so the developer's running server was never disturbed. "Before" is `main` at `76677e6`.

## Automated suites

| Suite | Command | Before | After |
|---|---|---|---|
| Java: unit + integration (JUnit 5, MockMvc, Testcontainers PostgreSQL 16 + Redis 7) | `./mvnw verify -Dskip.npm -Dskip.installnodenpm` | 812 tests, 0 failures, 0 errors, 0 skipped | **852 tests, 0 failures, 0 errors, 0 skipped** |
| JaCoCo: overall line coverage (rule ≥ 70%) | part of `verify` | 94.0% | **94.1%** — "All coverage checks have been met" |
| JaCoCo: security packages (rule ≥ 85% each) | part of `verify` | lowest `authn.passkey` 91.3% | lowest `authn.passkey` 91.3%; `oauth` 95.0, `oidc` 97.0, `keys` 93.0, `authn` 95.8, `authn.totp` 91.4, `delegation` 92.5, `ciba` 95.9 |
| Checkstyle | part of `verify` | 0 violations | **0 violations** |
| SpotBugs | part of `verify` | 0 bugs | **0 bugs** |
| User pages (React): ESLint, Vitest, build | `npm run lint && npm test && npm run build` | 113 passed | **113 passed** |
| Admin console (React): ESLint, Vitest, build | same | 73 passed | **73 passed** |
| MediBot agent: ruff, pytest | `uv run ruff check . && uv run ruff format --check . && uv run pytest` | 123 passed | **123 passed** |
| MediBot MCP server: ruff, pytest | same | 150 passed | **150 passed** |
| Demo client: ruff, pytest | same | 30 passed | **30 passed** |
| Threat-model test names exist | `python tests/security/check_threat_model.py` | 101 names OK | **106 names OK** (5 new rows/tests) |
| No secrets in logs | `python tests/security/check_logs.py <logs>` | OK (baseline server log) | **OK in 9 files**: every benchmark server log (old and new jar) and the full test-suite log |
| Dependency audit | `npm audit --omit=dev` in both frontends | 0 / 0 | **0 / 0** |

No test was disabled, skipped or weakened. Three tests now read a login code's Redis key through
`AuthorizationCodeStore.redisKey(code)` instead of building `"authcode:" + code` themselves, because the key is now
the code's hash (SEC-13); they check the same behaviour, and one of them additionally checks that the plain code is
not stored. `TotpFlowTest.aSetupExpires` builds its waiting set-up with the new encrypted form (SEC-05).

## New regression tests

| Test | Protects |
|---|---|
| `ApprovalConfirmationClaimTest` (6) | One passkey confirmation approves one payment, also with two copies of the session and 8 parallel requests (SEC-03) |
| `ConsentRetryTest.twoCopiesOfTheSessionCanUseTheRequestOnlyOnce`, `manyClicksAtTheSameMomentGiveExactlyOneCode` | One consent click → one code (SEC-03) |
| `RedisSessionTest` (5, two real server instances) | Shared sessions, cookie rules, logout everywhere, session-id change at login, no plain TOTP secret in Redis (REL-01, SEC-05) |
| `ClusterCacheEvictionTest` (3) | App changes and deletions reach other copies at once, after commit (SEC-06) |
| `ClusterEventsTest` (4) | Announcements wait for the commit; a failed announcement or handler never breaks the change (SEC-06, REL-06) |
| `ClientAuthLimiterTest` (5), `ClientAuthRateLimitTest` (2), `ClientAuthenticatorTest` (+6) | Wrong-secret limit per IP, 429 + `Retry-After`, audit row, no Redis call on success, the right secret always works (SEC-07) |
| `AgentConsentFlowTest.anAgentNeverGetsARefreshTokenEvenIfItsClientWereGivenTheGrant` | Agents never get refresh tokens (SEC-08) |
| `CibaFlowTest.manyPollsAndManyIntrospectionsAtTheSameMomentEachSucceedExactlyOnce` | 8 parallel polls → 1 token; 8 parallel introspections of a single-use token → 1 "active" |
| `RefreshTokenPurgeJobTest` (4) | Clean-up deletes only long-expired families; purged tokens are refused like unknown ones; reuse detection still works (REL-04) |
| `AuditServiceTest.withoutACallerTransactionTheRowIsOneAutocommitInsertAndIsCountedAtOnce` | The faster audit path still writes and counts the row (PERF-01) |
| `AuthorizeFlowTest.allowIssuesAOneTimeCodeInRedisThatExpires` (extended) | Only the code's hash is in Redis (SEC-13) |

## A regression found and fixed during the work

The first full run after adding the cross-copy cache announcements failed 3 tests in `ClusterCacheEvictionTest`
(`RedisException: Connection is closed`), although the class passed alone. Cause: the listener container was not a
Spring bean, so it kept a closed connection after Spring restarted the Redis connections (REL-06). After making it a
bean, the class passes inside the full suite (852/852).

## Live checks (packaged jar, `dev` profile, compose PostgreSQL and Redis)

| Check | Result |
|---|---|
| V14 migration on an existing V13 database | Applied in 0.07 s; the old jar still starts on V14 (Flyway warns, continues) |
| Redis stopped | `/introspect` → 500 after 2.07 s (never "active"); wrong app secret → 500 after 2.09 s; login → 500 after 2.04 s; machine `/token` (no Redis check needed) → 200 |
| Redis started again | `/introspect` → 200 active, pages work, no restart needed (Lettuce reconnects; listener re-subscribes) |
| Management port | `/actuator/health` on the public port → 404; on the management port → 200 (see OBS-01 in 10 for an exception seen locally) |
| OWASP ZAP baseline scan of `/login` (image already on the machine) | **0 failures, 6 warnings, 62 passes.** The only cookie without `HttpOnly` is `XSRF-TOKEN`, which the pages must read (CSRF defence); the session cookie is not affected. The rest are informational or missing cross-origin isolation headers. The scan does not log in, so it covers public pages only |
| Load tests | 03 and 09 |

## Not run

| Check | Reason |
|---|---|
| OpenID conformance suite | Needs the suite and manual browser steps |
| `helm lint` / install on `kind` | Tools not installed; no image pulls allowed |
| End-to-end demo (`tests/e2e`) | Needs every service plus a Gemini key running; the suites above cover each part |
