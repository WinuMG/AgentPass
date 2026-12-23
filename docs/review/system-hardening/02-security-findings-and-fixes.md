# 02 — Security findings and fixes

Every finding below was checked against the code on branch `fix/system-hardening` (from `main` at `76677e6`).
"Evidence" says how it was confirmed; "Regression test" names the test that now protects it. Line numbers are those
of the changed files on this branch.

Severity: **Critical**, **High**, **Medium**, **Low**, **Informational** (section 18 of the review brief).
No Critical issue was found.

SEC-03 and SEC-05 were **not holes in the old system**: with sessions in one server's memory, the lock worked and the
secret never left the process. They would have become holes the moment sessions moved to Redis (REL-01), so they had
to be fixed in the same change. They are listed for completeness and not counted as confirmed issues.

| ID | Title | Severity | Status |
|---|---|---|---|
| SEC-01 | Helm chart's issuer is `http://`, so the server refuses to start | High | Confirmed and fixed |
| SEC-02 | Helm chart sets no passkey (WebAuthn) domain, so passkeys fail in any deployment | High | Confirmed and fixed |
| SEC-03 | One-time steps guarded by an in-memory lock, useless once sessions are shared | High (prevented) | Fixed together with REL-01 |
| SEC-04 | Helm chart ships a default database password and no container hardening | High | Confirmed and fixed |
| SEC-05 | TOTP set-up secret would be stored in plain text in the shared session store | Medium (prevented) | Fixed together with REL-01 |
| SEC-06 | A deleted app, changed secret or deleted signing key keeps working on other server copies for up to 60 s | Medium | Confirmed and fixed |
| SEC-07 | No limit on wrong app secrets at `/token`, `/introspect`, `/revoke`, `/bc-authorize`, `/audit/events` | Low | Confirmed and fixed |
| SEC-08 | "Agents never get refresh tokens" relied on configuration only | Low | Confirmed and fixed |
| SEC-09 | A trusted API that is not a payment token's audience can use the token up at `/introspect` | Low | Requires approval |
| SEC-13 | Login (authorization) codes kept in Redis in plain text | Low | Confirmed and fixed |
| SEC-10 | MCP server blocks its event loop while fetching keys | — | False positive |
| SEC-11 | "Not an agent" cache could hide a suspended agent on other copies | — | False positive |
| SEC-12 | Duplicate payment after a lost answer from `pay` | — | Already fixed |

---

## SEC-01 — Helm chart's issuer is `http://`, so the server refuses to start

| Field | Detail |
|---|---|
| Severity / category | High / Security misconfiguration (OWASP A05), availability |
| Files | `deploy/helm/agentpass/values.yaml` (`config.issuer`), `templates/_helpers.tpl` (`agentpass.issuer`), `templates/configmap.yaml` |
| Root cause | The chart's default issuer was `http://agentpass.local`. `IssuerUrl` (server) refuses any `http://` issuer that is not `localhost`, because OAuth 2.1 requires TLS. The two were never tried together (no `helm install` in CI). |
| Evidence | `IssuerUrl.requireValid` rejects non-localhost `http`; the chart passed the value through unchanged. |
| Impact | `helm install` with default values gives pods that crash at start. Anyone "fixing" it by disabling the check would weaken security. |
| Original | `issuer: http://agentpass.local`, copied straight into `AGENTPASS_ISSUER`. |
| Improved | Default `https://agentpass.local`. A new helper `agentpass.issuer` stops `helm template`/`install` with a clear message if the value is empty, is not `https://`, or ends in `/`. TLS ends at the ingress (documented in README, "Running several copies"). |
| Compatibility | Only a broken default changes. A deployment that already set an `https://` issuer renders the same. |
| Regression test | Chart rendering is not run here (`helm` is not installed on this machine, see 08). Server side: `IssuerUrlTest` (unchanged) still proves `http://` is refused. |
| Performance impact | None. |

## SEC-02 — Helm chart sets no passkey (WebAuthn) domain

| Field | Detail |
|---|---|
| Severity / category | High / Broken authentication (feature unusable) |
| Files | `deploy/helm/agentpass/values.yaml` (`config.webauthn`), `templates/_helpers.tpl` (`agentpass.webauthnRpId`, `agentpass.webauthnOrigins`), `templates/configmap.yaml` |
| Root cause | The server reads `AGENTPASS_WEBAUTHN_RP_ID` / `AGENTPASS_WEBAUTHN_ORIGINS` (defaults `localhost`), but the chart never set them. |
| Impact | In any real deployment every passkey registration and login fails, and so does the passkey approval of payments (CIBA). Admins who need passkey-strength login cannot get it. |
| Improved | `config.webauthn.rpId` defaults to the issuer's host name, `config.webauthn.origins` to the issuer's origin; both can be overridden. |
| Compatibility | Additive. |
| Regression test | Not executable here (no `helm`); checked by reading the rendered template logic. Server-side origin/rp-id checks unchanged (`WebAuthnSettingsTest`). |

## SEC-03 — One-time steps guarded by an in-memory lock, useless once sessions are shared

| Field | Detail |
|---|---|
| Severity / category | High if left as it was after REL-01 / Race condition (CWE-362), single-use guarantee |
| Files / methods | `oauth/ConsentController.decide` (line 147: `claims.claim(...)`), `ciba/PasskeyApprovalConfirmation.use` (line 47), new `web/OneTimeClaims` |
| Root cause | "Allow" on the consent page and "use my passkey confirmation" for a payment were made single-use with `synchronized (WebUtils.getSessionMutex(session))`. That lock only exists inside one Java process. With sessions shared between server copies (REL-01), two clicks that land on two copies — or two requests reading their own copy of the session at the same moment — both pass. |
| Evidence | Code reading: the lock object is `WebUtils.getSessionMutex(session)`, a Java object that exists once per process; with Spring Session each request gets its own copy of the session, so there is nothing shared to lock on. The new tests model exactly that (two copies of one session) and now prove only one wins: `ConsentRetryTest.twoCopiesOfTheSessionCanUseTheRequestOnlyOnce`, `ApprovalConfirmationClaimTest.twoCopiesOfTheSessionCanUseOneConfirmationOnlyOnce`. They were written together with the fix, so a failing run against the old code was not recorded. |
| Impact (prevented) | With shared sessions and the old lock, one consent request could have produced two authorization codes, and one passkey confirmation could have approved two payments. |
| Original | `synchronized (WebUtils.getSessionMutex(session)) { read attribute; remove attribute; ... }` |
| Improved | `OneTimeClaims.claim(name, ttl)`: Redis `SET NX` on a hashed key. Exactly one request in the whole cluster wins; Redis errors are not caught, so the step fails closed. The consent request is put back (and the claim released) only when saving the consent fails, so the user can click Allow again (existing behaviour kept). |
| OOP / pattern | Single Responsibility: one small class owns "claim once"; both features reuse it (DRY). |
| Compatibility | Same answers for the single-click case; the second of two simultaneous clicks gets the same "no pending request" page it got before on a single server. |
| Regression tests | `ConsentRetryTest.manyClicksAtTheSameMomentGiveExactlyOneCode`, `ConsentRetryTest.twoCopiesOfTheSessionCanUseTheRequestOnlyOnce`, `ApprovalConfirmationClaimTest` (6 tests, including 8 parallel approvals → exactly 1). |
| Performance impact | One Redis `SET` per consent click / payment approval (human-speed paths only). |

## SEC-04 — Helm chart ships a default database password and no container hardening

| Field | Detail |
|---|---|
| Severity / category | High / Insecure defaults (OWASP A05, CWE-1188) |
| Files | `values.yaml` (`secrets.dbPassword`), `templates/secret.yaml`, `templates/deployment.yaml` |
| Root cause | `dbPassword: change-me` was a working default; the pod had no `securityContext`. |
| Impact | A deployment that forgot the value ran with a publicly known password. Without a security context the container could gain privileges, write to its file system, and the service-account token was mounted for no reason. |
| Improved | `DB_PASSWORD` is `required` (install stops without it). Pod: `runAsNonRoot`, `seccompProfile: RuntimeDefault`, `automountServiceAccountToken: false`. Container: `allowPrivilegeEscalation: false`, `readOnlyRootFilesystem: true` (a small `/tmp` `emptyDir` for Tomcat), all Linux capabilities dropped. Also a `startupProbe` and `terminationGracePeriodSeconds: 45` (REL-03). |
| Compatibility | An install that relied on `change-me` must now pass a password: intended. |
| Regression test | Not executable here (no `helm`/`kind`); the image already runs as user 10001 (`server/Dockerfile`). |

## SEC-05 — TOTP set-up secret would be stored in plain text in the shared session store

| Field | Detail |
|---|---|
| Severity / category | Medium / Sensitive data exposure (CWE-312) |
| Files / methods | `authn/totp/PendingTotpSetup` (record now holds `sealedSecret`), `TotpService.sealPending` / `openPending` (lines 139–145), `TotpSetupController.start/qr/confirm` (lines 82, 98, 117) |
| Root cause | While a user sets up two-step login, the new TOTP secret waited in the HTTP session. In memory that was acceptable; once sessions are stored in Redis (REL-01) it would be a readable secret in Redis. |
| Improved | The secret is encrypted with the master key (`SecretBox`, bound to the user id) before it goes into the session, like every stored secret. |
| Compatibility | No visible change; a set-up started before the upgrade must be started again (sessions are new anyway). |
| Regression test | `RedisSessionTest.aTwoStepSetupInProgressNeverPutsThePlainSecretIntoRedis`; `TotpFlowTest` (18 tests). |

## SEC-06 — Changes kept working on other server copies for up to 60 s

| Field | Detail |
|---|---|
| Severity / category | Medium / Broken access control under scale-out (stale authorization data) |
| Files / methods | new `web/ClusterEvents`, `web/ClusterEventsConfig`; `oauth/ClientCacheEvictor.changed` / `afterSingletonsInstantiated`; `oauth/ClientCache.forget`; `keys/KeyRotationService` (constructor subscription, `keysChanged`) |
| Root cause | Each copy caches apps for 30 s (`ClientCache`) and public signing keys for 60 s (`PublicKeySource`). Changes evicted the cache only in the copy that made them. |
| Impact | With two replicas: a deleted app, a rotated client secret, or a removed scope kept working on the other copy for up to 30 s; a deleted (leaked) signing key was still trusted there for up to 60 s. |
| Improved | After the database commit, the copy that made the change publishes it on a Redis channel; every copy drops the entry (apps) or reloads (keys). If Redis cannot deliver it, the old 30/60-second limits still apply; a failed publish never fails the change. The listener container is a Spring bean, so it re-subscribes when Redis connections are re-created. |
| OOP / pattern | Observer (publish/subscribe) — chosen over the simpler "shorter cache time" because a shorter time still leaves a window and costs database reads on the hot `/token` path. |
| Regression tests | `ClusterCacheEvictionTest` (3 tests: a change and a deletion announced by another copy take effect at once; a local delete announces after commit). |
| Performance impact | No Redis call on any request path; one publish per admin change. |

## SEC-07 — No limit on wrong app secrets

| Field | Detail |
|---|---|
| Severity / category | Low / Brute force (OWASP API2, CWE-307) |
| Files / methods | new `oauth/ClientAuthLimiter`; `oauth/ClientAuthenticator.authenticate` (line 53), `wrongCredentials` (line 132); `ClientAuthentication.Failed.tooManyAttempts`; `OAuthResponses.clientError` (line 54) |
| Root cause | Endpoints that authenticate an app had no failure counter. Secrets are 256-bit random values, so guessing is not practical — this is defence in depth and an audit signal. |
| Improved | Wrong secrets are counted per IP address in Redis (15-minute window, 50 by default, `agentpass.client-auth-max-failures`). Past the limit, further wrong secrets from that address get `429 invalid_client` with `Retry-After: 900`, and one `client.auth_rate_limited` audit row is written. **The right secret always works.** The first version refused right secrets from that address too; the final review rejected that, because the Helm chart's default (`trustedProxies` empty) makes every client look like the ingress, so one bad caller could have locked out every app for 15 minutes. Counting per app was rejected for the same reason. The state is remembered in memory, so the **success path makes no Redis call**. |
| Compatibility | Valid clients are unaffected. The console's audit page shows the new event ("Too many wrong app secrets"). |
| Regression tests | `ClientAuthLimiterTest` (5), `ClientAuthRateLimitTest` (2), `ClientAuthenticatorTest` (6 new, including `pastTheLimitTheRightSecretStillWorks`). |

## SEC-08 — "Agents never get refresh tokens" relied on configuration only

| Field | Detail |
|---|---|
| Severity / category | Low / Defence in depth for a mandatory invariant |
| Files / methods | `oauth/TokenController` lines 130–131 (refresh grant refused for agents) and 203 (no refresh token in the code flow for agents) |
| Root cause | Agents' clients are created without the `refresh_token` grant, which was the only guard. A database edit or a future admin bug could have given an agent long-lived tokens. |
| Improved | The token endpoint itself refuses: no refresh token is issued to an agent's client, and `grant_type=refresh_token` from an agent gets `unauthorized_client`. |
| Regression test | `AgentConsentFlowTest.anAgentNeverGetsARefreshTokenEvenIfItsClientWereGivenTheGrant` (forces the grant in the database, then proves both paths refuse). |

## SEC-09 — Non-audience trusted API can use up a single-use token at `/introspect`

| Field | Detail |
|---|---|
| Severity / category | Low / Authorization (resource binding) |
| File / method | `oauth/IntrospectionController.introspect` (single-use check, line 89) |
| Evidence | Any client listed in `agentpass.introspection-clients` may introspect any token; the first introspection of a single-use payment token uses it up, whoever asks. |
| Impact | Only an already-trusted API can do this (default list: `medibot-mcp` alone, which is also the payment API). The worst case is a denied payment the user must approve again; no money moves. |
| Why not fixed | A fix needs a new setting that maps each trusted API's client id to its resource URI, i.e. a configuration contract change. Recorded in 10 as **requires approval**. |

## SEC-13 — Login codes kept in Redis in plain text

| Field | Detail |
|---|---|
| Severity / category | Low / Sensitive data at rest (CWE-312); NFR "all secrets hashed or encrypted at rest" |
| File / method | `oauth/AuthorizationCodeStore.issue` / `consume`, new `redisKey(code)` |
| Root cause | A waiting code was stored under `authcode:<code>`, while the "used" marker, CIBA tickets, client secrets and refresh tokens were already stored as SHA-256 hashes. |
| Impact | Someone able to read Redis (a backup, a misconfigured replica) could see codes that are still valid for up to 60 s. Redeeming one still needs the PKCE verifier and, for confidential apps, the app secret, so the impact is low. |
| Improved | The key is `authcode:<sha256(code)>`. A code issued before the upgrade (at most 60 s old) is refused like an expired one, and the user simply logs in again. |
| Regression tests | `AuthorizeFlowTest.allowIssuesAOneTimeCodeInRedisThatExpires` (now also checks that the plain code is not a key); `SecurityChecklistTest`, `TokenEndpointTest`, `AuthorizationCodeReuseTest` (89 tests in the affected classes pass). |

## SEC-10 — MCP server blocks its event loop while fetching keys (false positive)

`medibot/mcp-server/auth.py` calls `httpx.get` for the JWKS, but `verify_token` runs it through
`anyio.to_thread.run_sync`, so the event loop is never blocked. No change.

## SEC-11 — "Not an agent" cache could hide a suspended agent (false positive)

`agents/AgentAccess` caches only "this client id is not an agent" (5 min). Agent client ids are new random values that
never existed before, and an agent's own state (suspended, revoked, owner disabled) is read from the database on
every call. Nothing security-relevant can be stale. No change.

## SEC-12 — Duplicate payment after a lost `pay` answer (already handled)

If MediBot loses the answer to `pay`, it gives the order back to the chat, so a second approval could try to pay
again. The MCP server refuses a second payment of a paid order under a lock (`data.py`, `mark_paid` → "This order
is already paid"), so money cannot move twice. No change.

## Security invariants (brief, section 15) and the tests that protect them

| Invariant | Protected by |
|---|---|
| Unauthorized scopes rejected | `TokenEndpointTest`, `ClientCredentialsTest`, `AuthorizeFlowTest` |
| Risky scopes never in long-lived consents | `AgentConsentFlowTest` |
| Agents never get refresh tokens | `AgentConsentFlowTest.anAgentNeverGetsARefreshTokenEvenIfItsClientWereGivenTheGrant` (new) |
| Delegated tokens short-lived and audience-bound | `TokenExchangeTest`, `CibaFlowTest.approvedWithAPasskeyTheAgentCollectsOneShortTokenForThatActionOnce` |
| Consent revocation enforced at once | `ConsentRevocationTest.revokingStopsTheAgentAtOnce` |
| Payments need CIBA approval; tokens bound to the payment | `CibaFlowTest.aNamedPaymentIsWhatKasunSeesWhatTheTokenSaysAndWhatTheApiIsTold`, MCP `tests/test_orders_and_payments.py` |
| Single-use tokens single-use, also under concurrency | `CibaFlowTest.manyPollsAndManyIntrospectionsAtTheSameMomentEachSucceedExactlyOnce` (new) |
| Authorization codes single-use | `AuthorizationCodeReuseTest`, `ConsentRetryTest.manyClicksAtTheSameMomentGiveExactlyOneCode` (new) |
| Refresh reuse detection | `RefreshTokenTest.twoRequestsWithTheSameTokenAtOnceLetOnlyOneThrough`, `RefreshTokenPurgeJobTest.reuseDetectionStillWorksInAFamilyTheJobLeftAlone` (new) |
| Audit append-only; failures audited | `AuditTrailTest`, `AuditServiceTest`, `ClientAuthRateLimitTest.theBlockIsInTheAuditLog` (new) |
| No secrets in logs | `tests/security/check_logs.py` over the server and test logs (08) |
| Admin needs strong login | `AdminApiTest`, `SecurityChecklistTest` |
| Signing-key rotation safe | `KeyRotationTest` |
| Redis failure never grants access | `ConsentRevocationTest.theDatabaseStillSaysRevokedWhenRedisForgets`; `OneTimeClaims` and `ClientAuthLimiter` do not catch Redis errors |
