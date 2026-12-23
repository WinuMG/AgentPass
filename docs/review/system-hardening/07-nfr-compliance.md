# 07 — Non-functional requirement compliance

Source: `AgentPass_Project_Documentation.pdf`, section 3.2. "Met" is used only where this review has evidence.
"Not verified" means the check needs something this review could not run on this machine (named in each row).

| Area | Target (documentation) | Measured / evidence | Status |
|---|---|---|---|
| Performance | Token endpoint 3,000+ req/s with p99 < 20 ms on a laptop ("measure and report your real number") | Before: 1,641–1,736 req/s, p99 5.1–8.3 s. After: 2,942–2,983 req/s (of 3,000 offered), median 3.4–4.9 ms, p99 116–413 ms, 0 errors (03) | **Not met** (throughput ≈ met; p99 not). Real number reported, as the documentation asks |
| Security | Follow OAuth 2.0 Security BCP (RFC 9700) | `SecurityChecklistTest` (one test per checklist item), PKCE S256 only, exact redirect matching, refresh rotation + reuse detection, audience-restricted tokens; all pass. Findings and fixes in 02 | Met (by tests) |
| Security | No secrets in logs | `tests/security/check_logs.py` over the server logs of every benchmark run and the full test-suite log: "no tokens, passwords or secrets" | Met |
| Security | All secrets hashed or encrypted at rest | Passwords Argon2id; client secrets, refresh tokens, CIBA tickets SHA-256; signing keys and TOTP secrets encrypted with the master key. Two gaps closed by this review: login codes were kept in Redis in plain text, now as SHA-256 (SEC-13); and the TOTP secret during set-up is now encrypted before it is stored in the (now shared) session (SEC-05, `RedisSessionTest.aTwoStepSetupInProgressNeverPutsThePlainSecretIntoRedis`) | Met |
| Standards | Pass the OpenID Foundation conformance tests (Basic OP) | Run 2 instructions exist (`tests/conformance/run-2`), but no recorded result (`results.md`) exists in the repository, and the suite needs manual steps (screenshots, browser). Not run in this review | **Not verified** |
| Reliability | Stateless; several copies behind a load balancer | Was not true (sessions in memory, per-copy caches, JVM locks). Now: sessions in Redis, cross-copy cache announcements, Redis-based one-time claims. Proven with two real server instances (`RedisSessionTest`), `ClusterCacheEvictionTest`, `ConsentRetryTest`, `ApprovalConfirmationClaimTest`. Helm chart fixed (01, 04) but not installed on a cluster here | **Met in tests**; Kubernetes deployment not verified |
| Reliability (implied) | Fail closed when a dependency fails | Live check with Redis stopped: `/introspect` → 500 in 2.07 s (never "active"), wrong app secret → 500 in 2.09 s, login → 500 in 2.04 s; machine `/token` (needs no Redis check) kept working; everything recovered when Redis returned, without a restart (08) | Met |
| Observability | Every request produces an OpenTelemetry trace; key metrics in Grafana | Prometheus metrics on the management port (`AuditMetricsTest`, `ManagementPortTest`); tracing through the OpenTelemetry Java agent and Grafana/Tempo in `deploy/docker-compose.yml` (README, "Monitoring"). Not run in this review | **Not verified** in this review |
| Portability | One command with Docker Compose; Kubernetes via Helm | Compose's PostgreSQL and Redis were used for every benchmark. Helm chart corrected (it could not start before, SEC-01), but `helm`/`kind` are not installed here and no new images were pulled (owner's instruction), so the chart was checked by reading only | Compose: partly verified. Helm: **not verified** |
| Code quality | 70%+ unit-test coverage on core packages; CI runs tests and a linter on every push | JaCoCo line coverage 94.0% overall (before 94.0%); every configured security package ≥ 85% (lowest: `authn.passkey` 91.3%); Checkstyle 0, SpotBugs 0. CI (`.github/workflows/ci.yml`) runs `mvnw verify`, both frontends' lint/test/build, and ruff + pytest for every Python project on every push and pull request | Met |

## Why the performance target is not met, and what would change it

At 3,000 req/s, every `/token` request commits one audit row to PostgreSQL. On this laptop PostgreSQL runs inside
Docker Desktop's WSL 2 virtual machine, next to the load generator and other containers; during the baseline the
machine's CPU was at 92% while the Java process used 13%. The server is now efficient enough that the median request
takes ~4 ms, but the slowest 1% wait for database commits.

Options (none applied; each is the owner's decision, see 10):
1. Measure on dedicated hardware with a native PostgreSQL (no code change; may meet the target as it is).
2. Write success audit rows asynchronously or in batches (likely meets the target; weakens audit durability —
   declined for this review).
3. Relax the target to the measured value with the explanation above.
