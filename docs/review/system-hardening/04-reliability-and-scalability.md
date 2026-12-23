# 04 — Reliability and scalability

The documentation's reliability target is: *"Server is stateless, so you can run several copies behind a load
balancer."* The Helm chart runs two copies. This file lists what stopped that from working, and how the server now
behaves when a dependency fails.

| ID | Title | Severity | Status |
|---|---|---|---|
| REL-01 | Browser sessions lived in each server's memory | High | Confirmed and fixed |
| REL-02 | No timeouts on Redis and database calls: an outage made requests hang for up to 60 s | Medium | Confirmed and fixed |
| REL-03 | Pods were killed before in-flight requests finished; slow starts were restarted | Medium | Confirmed and fixed |
| REL-04 | Expired refresh-token rows were never deleted | Medium | Confirmed and fixed |
| REL-05 | Virtual-thread pinning in the signing-key cache | Medium | Confirmed and fixed |
| REL-06 | Cache announcements stopped for good after a Redis reconnect | Medium | Confirmed and fixed (found during this work) |
| REL-07 | Audit table grows without limit | Informational | Requires approval |
| REL-08 | MediBot keeps its sessions in its own memory | Informational | Accepted limitation |

(SEC-03 and SEC-06 in file 02 are also scale-out problems: one-time steps and caches across copies.)

---

## REL-01 — Browser sessions lived in each server's memory

| Field | Detail |
|---|---|
| Files | `server/pom.xml` (new `spring-boot-starter-session-data-redis`), `application.yml` (`spring.session.*`), new `config/SessionConfig` (cookie rules) |
| Root cause | Tomcat's default in-memory `HttpSession`. |
| Impact | With two copies a login, a consent page in progress, a two-step login or a passkey ceremony works only if every request reaches the same pod; any restart or rolling update logged everyone out. |
| Improved | Spring Session stores sessions in Redis (`agentpass:session:*`, 30-minute idle timeout, saved when an attribute changes). Kept exactly: cookie name `AGENTPASS_SESSION`, `HttpOnly`, `SameSite=Lax`, `Path=/`, `Secure` when `COOKIE_SECURE=true` or the request is https (`SessionConfig`, because Spring Session's own serializer would ignore the existing setting), and the session-id change at login (fixation defence). Endpoints called by apps (`/token`, `/introspect`, `/jwks.json`, ...) still never create a session, so the hot paths make no extra Redis call. Every session attribute was checked to be serializable; the TOTP secret is encrypted first (SEC-05). |
| Decision | Chosen by the project owner over sticky sessions (one new dependency, Boot-managed version, no new infrastructure: Redis is already required). |
| Regression tests | `RedisSessionTest` (5, real HTTP against two running server copies): session stored in Redis with the right cookie rules; login on copy A works on copy B; logout on B ends it on A; the id changes at login; no plain TOTP secret in Redis. Every existing MockMvc test that uses a mock session still passes (those tests keep the in-memory mock session on purpose; `RedisSessionTest` turns the real Redis store back on). |
| Failure mode | Redis down → pages that need a session fail (closed); API endpoints that do not use sessions are unaffected. |

## REL-02 — No timeouts on Redis and database calls

| Field | Detail |
|---|---|
| File | `server/src/main/resources/application.yml` |
| Root cause | Defaults: Lettuce waits 60 s for a Redis answer; Hikari waits 30 s for a database connection. |
| Impact | During an outage every request thread waits up to a minute before the fail-closed answer, requests pile up, and the pod looks dead to Kubernetes. |
| Improved | Redis: `timeout: 2s`, `connect-timeout: 1s`. Hikari: `connection-timeout: 3000` ms, `validation-timeout: 2000` ms. Every check that needs Redis or the database already answers "no" on an error; now it answers within seconds. |
| Regression test | All suites pass with the new values (08). A live "stop Redis" check is reported in 08. |

## REL-03 — Shutdown and start-up in Kubernetes

| Field | Detail |
|---|---|
| Files | `application.yml` (`server.shutdown: graceful`, `spring.lifecycle.timeout-per-shutdown-phase: 30s`), `templates/deployment.yaml` |
| Root cause | The pod's grace period (Kubernetes default 30 s) was not longer than Spring's shutdown phase, and the probes used fixed `initialDelaySeconds`, so a slow first start (Flyway, key loading) could be killed by the liveness probe. |
| Improved | Graceful shutdown made explicit (30 s for in-flight requests) and `terminationGracePeriodSeconds: 45` so Kubernetes never kills a pod mid-drain. A `startupProbe` (up to 3 minutes) replaces the fixed delays; liveness and readiness start after it. |
| Regression test | Not executable here (no Kubernetes cluster); configuration reviewed. |

## REL-04 — Expired refresh-token rows were never deleted

| Field | Detail |
|---|---|
| Files | new `oauth/RefreshTokenPurgeJob` (`purgeExpired`), new migration `V14__lookup_indexes.sql` (`ix_refresh_tokens_expires_at`, `ix_refresh_tokens_parent`) |
| Root cause | Rows are kept for reuse detection, but nothing removed them after the family's 30-day lifetime ended. |
| Impact | `refresh_tokens` grows with every login and every refresh forever (one row per refresh). |
| Improved | A nightly job (03:45, `agentpass.refresh-token-purge-cron`) deletes rows that expired more than a day ago, 1,000 per statement with `FOR UPDATE SKIP LOCKED` (no long locks, safe with two copies running it at once). Expired tokens were already refused with `invalid_grant`; a deleted one gets the same answer. Reuse detection inside a live family is untouched. |
| Evidence for the index | Without an index on `parent_id`, deleting 1,000 rows took **43.3 s** on 500,000 rows (Postgres checks each deleted row's children by scanning the table); with it **28.7 ms** (03). |
| Regression tests | `RefreshTokenPurgeJobTest` (4). |

## REL-05 — Virtual-thread pinning in the signing-key cache

| Field | Detail |
|---|---|
| File / method | `keys/PublicKeySource.current` / `load` / `reloadIfDue` (lines 37, 65, 85–97) |
| Root cause | `load` was `synchronized` and reads the database inside. On Java 21, a virtual thread waiting for a monitor pins its carrier thread; if all carriers are pinned behind one database read, the server stalls. |
| Improved | `ReentrantLock` (does not pin). When the cached keys are merely old, one thread reloads (`tryLock`) and the others keep using the current keys instead of queueing. |
| Regression tests | `AccessTokenVerifierTest` (25, including the "unknown kid reloads at most once per interval" guard), `KeyRotationTest` (11). |

## REL-06 — Cache announcements stopped after a Redis reconnect

| Field | Detail |
|---|---|
| File | `web/ClusterEvents`, new `web/ClusterEventsConfig` |
| Root cause | The first version of SEC-06 created its Redis listener container privately. Spring stops and re-creates Redis connections in some situations (seen in the full test run, where Spring pauses and resumes cached test contexts); the private container kept a closed connection and never re-subscribed, silently disabling the cross-copy announcements. |
| Evidence | Full `mvnw verify`: `ClusterCacheEvictionTest` failed with `RedisException: Connection is closed` although it passed alone. |
| Improved | The container is a Spring bean, so it stops before and starts after the connection factory and re-subscribes every handler. |
| Regression test | `ClusterCacheEvictionTest` passes inside the full suite (08). |

## REL-07 — Audit table grows without limit (requires approval)

`audit_events` is append-only by design and enforced by a database trigger (FR-15). Deleting old rows would change a
documented guarantee, so no retention job was added. Options for the owner (file 10): keep everything; or move rows
older than N months to cold storage by a separate, audited database role.

## REL-08 — MediBot sessions in memory (accepted limitation)

The MediBot demo agent is one process by design; its chat sessions and token cache live in memory and are bounded
(`MAX_SESSIONS`, idle and absolute lifetimes). Running several MediBot copies would need shared storage; out of scope.

## Failure behaviour (checked in code and tests)

| Failure | Behaviour | How it is known |
|---|---|---|
| Redis down | Login limits, codes, CIBA, revocation checks, one-time claims and sessions fail with an error, never "allowed"; within 2 s | Code: none of these catch Redis errors; `ConsentRevocationTest`; live check in 08 |
| Redis restarts | Pub/sub listener re-subscribes (REL-06); session users log in again only if Redis lost its data | `ClusterCacheEvictionTest` in the full suite |
| Database down | Hikari gives up after 3 s; the request fails with 500; nothing is half-written (transactions) | Configuration; existing transaction tests |
| Two copies run a key rotation at once | Exactly one next/active key | `KeyRotationTest.twoPromotesAtOnceLeaveExactlyOneActiveKey`, `twoRotatesAtOnceMakeOneNextKey` |
| Concurrent refresh with one token | One succeeds; reuse detection revokes the family | `RefreshTokenTest.twoRequestsWithTheSameTokenAtOnceLetOnlyOneThrough` |
| Concurrent CIBA polls / introspections | Exactly one token, exactly one "active" | `CibaFlowTest.manyPollsAndManyIntrospectionsAtTheSameMomentEachSucceedExactlyOnce` |
| Concurrent consent clicks | Exactly one code | `ConsentRetryTest.manyClicksAtTheSameMomentGiveExactlyOneCode` |
| Gemini (LLM) slow or failing | 60 s timeout, at most 2 retries (the model call only); payments are never retried | `medibot/agent/medibot.py` (`timeout=60`, `max_retries=2`), `tools.py` (`_pay` calls once) |
| MediBot agent loop | Bounded: `RECURSION_LIMIT = 16` graph steps per message; CIBA polling stops at the request's deadline | `medibot/agent/medibot.py`, `ciba.py` |
