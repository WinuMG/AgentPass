# 10 — Production readiness report

**Scope.** A hardening review of the implemented AgentPass system (server, user pages, admin console, MediBot agent
and tools API, database, Redis, Docker and Helm), done on branch `fix/system-hardening` from `main` at `76677e6`.
The system was improved, not redesigned: the modular monolith, the custom OAuth 2.1 / OpenID Connect code and the
technology stack are unchanged, and no API contract or user workflow changed.

## Verdict

**Ready for a single-region production deployment behind TLS, with three conditions:**

1. Install the corrected Helm chart once on a real cluster before go-live (`helm lint`, `helm install`, a login and a
   passkey on two replicas). This review could not run Kubernetes on its machine (section "Not verified").
2. Put a request-rate limit at the ingress for `/token` and the other app-facing endpoints (wrong secrets are limited
   by AgentPass itself now; plain floods are not).
3. Decide the open items below that need the owner's approval, in particular the performance target.

Security-critical behaviour (consent, single-use codes and tokens, payment approval, refresh-token reuse detection,
revocation, fail-closed Redis checks) is covered by automated tests that all pass, including new concurrency tests.

## Totals

| | Count |
|---|---|
| Confirmed issues (Critical / High / Medium / Low) | 19 (0 / 4 / 7 / 8) |
| Fixed | 17 |
| Prevented (would have come with shared sessions) | 2 (SEC-03, SEC-05) |
| Remaining | 2 (SEC-09 requires approval; CQ-04 accepted limitation) |
| Informational and open items | listed under "Remaining risks" below |
| False positives / already handled | 3 |
| New dependencies | 1: `spring-boot-starter-session-data-redis` (version managed by Spring Boot; Redis was already required) |
| New database migration | 1: `V14__lookup_indexes.sql` (indexes only; V1–V13 untouched) |

## What improved

**Security** (02): the Helm chart now starts (https issuer) and configures passkeys; no default database password,
hardened containers; single-use steps stay single-use across server copies; login codes and TOTP set-up secrets
never reach Redis in plain text; changes to apps and signing keys take effect on every copy at once; repeated wrong
app secrets are answered `429` and audited; agents can never receive refresh tokens even if misconfigured.

**Performance** (03): `/token` at 3,000 req/s went from ~1,700 req/s with p99 5–8 s to ~2,960 req/s with median
~4 ms and p99 0.12–0.41 s, with the audit log still written durably for every token. New indexes cut user-scoped
token queries from 30–40 ms to under 1 ms and a 1,000-row delete from 43 s to 29 ms (500,000-row data set).

**Reliability and scalability** (04): sessions in Redis, so several copies and rolling updates work; 2-second Redis
and 3-second database time limits so outages fail closed quickly; graceful shutdown aligned with Kubernetes; a
nightly clean-up of expired refresh tokens; no virtual-thread pinning in the key cache.

**Code quality, OOP and patterns** (05, 06): one reusable "claim once" component instead of four copies of lock
code; an observer (Redis pub/sub) for cross-copy cache changes; a separate limiter composed into client
authentication; dead code removed; operator settings made configurable with safe defaults.

## Modified files

Server code: `audit/AuditEventType`, `audit/AuditService`, `authn/totp/{MfaController, PendingTotpSetup,
TotpService, TotpSetupController}`, `ciba/PasskeyApprovalConfirmation`, `delegation/TokenExchangeHandler`,
`keys/{KeyRotationService, PublicKeySource}`, `oauth/{AuthorizationCodeStore, ClientAuthentication,
ClientAuthenticator, ClientCache, ClientCacheEvictor, ConsentController, OAuthResponses, TokenController}`;
new: `config/SessionConfig`, `oauth/{ClientAuthLimiter, RefreshTokenPurgeJob}`, `web/{ClusterEvents,
ClusterEventsConfig, OneTimeClaims}`.
Configuration: `server/pom.xml`, `application.yml`, new `db/migration/V14__lookup_indexes.sql`.
Deployment: `deploy/helm/agentpass/{values.yaml, templates/_helpers.tpl, configmap.yaml, deployment.yaml,
secret.yaml}`.
Frontend: `console/src/api/audit.ts` (3 labels).
Tests: 7 new test classes (`ApprovalConfirmationClaimTest`, `RedisSessionTest`, `ClientAuthLimiterTest`,
`ClientAuthRateLimitTest`, `ClusterCacheEvictionTest`, `RefreshTokenPurgeJobTest`, `ClusterEventsTest`), new tests
in `AgentConsentFlowTest`, `AuditServiceTest`, `CibaFlowTest`, `ClientAuthenticatorTest`, `ConsentRetryTest`, small
updates in `AuthorizeFlowTest`, `SecurityChecklistTest`, `TokenEndpointTest`, `TotpFlowTest`, and the test properties.
Documentation: `README.md`, `docs/architecture.md`, `docs/threat-model.md`, `tests/k6/token.js` (comment), and
this folder.

## Remaining risks and items needing a decision

| ID | Item | Why it is open | Recommendation |
|---|---|---|---|
| NFR-PERF | `/token` p99 < 20 ms at 3,000 req/s is not met on the test laptop (p99 116–413 ms) | Each token commits one durable audit row; PostgreSQL runs in a laptop VM | Measure on production-like hardware first. If still missed, choose between asynchronous success audit rows (weaker durability) and a revised target |
| SEC-09 | A trusted API that is not a payment token's audience could use the token up at `/introspect` | Fix needs a new setting mapping each trusted API to its resource | Approve the setting; low urgency (one trusted API today) |
| REL-07 | `audit_events` grows forever | It is append-only by requirement (FR-15) | Decide a retention policy (for example archive after 12 months by a separate, audited role) |
| SCOPES | The list of known scopes and their consent text is in code (`ScopeDescriptions`) | Making it configurable adds a configuration contract | Approve if new APIs with new scopes are expected after hand-over |
| CQ-04 | One package cycle across 8–11 feature packages | Large refactor with no user-visible benefit before hand-over | Plan after hand-over (move shared settings; a `GrantHandler` interface) |
| OBS-01 | Locally, a server started right after another one was stopped sometimes served actuator health on the public port instead of the separate management port (seen with the old and the new jar; not reproduced with a 3-second gap) | Cause not found; only seen on this Windows laptop with Git Bash | Check once on the cluster that port 8080 does not answer `/actuator/health` and 9091 does. Metrics stay locked unless the port is separate |
| REL-08 | MediBot agent keeps sessions in memory | Demo agent, one copy by design | Accepted |
| JWT-REV | APIs that only check signatures accept a revoked token until it expires (≤ 15 min, agents ≤ 5) | Inherent to JWTs; documented in the threat model | Sensitive tools must use `/introspect` (MediBot's `pay` does) |

## Not verified in this review

| Item | Reason |
|---|---|
| OpenID Foundation conformance (Basic OP) | Needs the conformance suite and manual steps; no recorded result exists in the repository |
| Helm chart rendering and installation | `helm` and `kind` are not installed here; no new images could be pulled |
| OpenTelemetry traces in Grafana | Needs the monitoring stack and the Java agent running |
| CPU and memory after the change | Not captured in the after runs |
