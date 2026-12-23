# 09 — Before and after

"Before" is `main` at `76677e6`; "after" is branch `fix/system-hardening`. Load numbers are for `/token` at
3,000 req/s offered, 60 s, on the laptop described in 03 (Intel i7-13620H, 16 GB, Windows 11, PostgreSQL and Redis
in Docker Desktop, k6 on the same machine). Ranges cover every comparable run; single values are single runs. The "after" jar was built
before the last two small changes (SEC-13, and letting right app secrets through past the SEC-07 limit); neither adds
work to a successful `client_credentials` request, and the load tests were not repeated for them.

| Metric | Before | After | Improvement | Status |
|---|---|---|---|---|
| `/token` throughput (achieved of 3,000 req/s) | 1,641 – 1,736 req/s | 2,942 – 2,983 req/s | ≈ +70–80% | Measured |
| `/token` average latency | 1.10 – 1.17 s | 9.5 – 36.6 ms | ≈ 30–120× lower | Measured |
| `/token` median latency | 0.94 – 1.01 s | 3.4 – 4.9 ms | ≈ 200–300× lower | Measured |
| `/token` p95 latency | 1.83 – 2.21 s | 38 – 207 ms | ≈ 9–60× lower | Measured |
| `/token` p99 latency | 5.07 – 8.31 s | 116 – 413 ms | ≈ 12–70× lower | Measured; NFR target (20 ms) **not met** |
| `/token` error rate | 0% | 0% | — | Measured (the old code queued up to 11 s instead of failing) |
| `/introspect` p99 at 3,000 req/s | 38.0 ms (1 run) | 11.0 – 35.8 ms (2 runs) | Within run-to-run noise; no claim | Measured |
| `/jwks.json` p99 at 3,000 req/s | 1.0 ms | 1.0 – 1.5 ms | No change (none expected) | Measured |
| CPU usage | Baseline: machine 92%, AgentPass JVM 13% during `/token` load | Not measured in the after runs | — | Not measured (after) |
| Memory | JVM heap fixed at 1 GB (`-Xms1g -Xmx1g`) in both | Same | — | Not measured beyond the fixed heap |
| Database round trips per `/token` | 3 for the audit row (begin, insert, commit) + client lookup when not cached | 1 for the audit row + client lookup when not cached | −2 per request | From the code path (`AuditService.record`) |
| Hikari connection wait at peak | 1,983 requests waiting, avg 0.79 s (10 of 10 busy) | Not measured in the same way | — | Before measured; after inferred from latency |
| Query time: tokens of a user (500k rows) | 39.9 ms | 0.73 ms | 55× | Measured (`EXPLAIN ANALYZE`) |
| Query time: tokens of a user at one app | 29.1 ms | 0.056 ms | ≈ 500× | Measured |
| Delete 1,000 expired refresh tokens | 43,334 ms | 28.7 ms | ≈ 1,500× | Measured |
| Redis operations per `/token` (success) | 0 | 0 | No added Redis work on the hot path (the new failure limiter only counts failures) | From the code path |
| Redis operations per browser request with a session | 0 (sessions in memory) | 1–2 (Spring Session read; write when changed) | Cost of running several copies | From design; not measured |
| Frontend bundle: user pages JS | 301.78 kB (93.70 kB gzip) | 301.78 kB (93.70 kB gzip) | — | Measured |
| Frontend bundle: console JS | 316.38 kB (96.01 kB gzip) | 316.54 kB (96.05 kB gzip) | +0.16 kB (3 labels) | Measured |
| Java tests | 812, 0 failing | 852, 0 failing | +40 tests | Measured |
| Line coverage (JaCoCo) | 94.0% | 94.1% | +0.1 pt | Measured |
| Lowest security-package coverage | `authn.passkey` 91.3% | `authn.passkey` 91.3% | — (rule: ≥ 85%) | Measured |
| Checkstyle / SpotBugs | 0 / 0 | 0 / 0 | — | Measured |
| Frontend tests (pages / console) | 113 / 73 | 113 / 73 | — | Measured |
| Python tests (agent / MCP / demo client) | 123 / 150 / 30 | 123 / 150 / 30 | — | Measured |
| `npm audit` (production dependencies) | 0 / 0 vulnerabilities | 0 / 0 | — | Measured |
| Confirmed security findings open | 8 (SEC-01, 02, 04, 06, 07, 08, 09, 13 in 02) | 1 (SEC-09, requires approval) | −7 | Counted |

## Conditions to repeat the measurement

1. `docker compose -f deploy/docker-compose.yml up -d postgres redis`, a fresh database, a random master key.
2. `java -Xms1g -Xmx1g -jar server/target/agentpass-0.1.0-SNAPSHOT.jar --spring.profiles.active=dev` with
   `PORT`, `AGENTPASS_ISSUER` and `AGENTPASS_WEBAUTHN_ORIGINS` pointing at the chosen port.
3. `k6 run -e BASE_URL=http://localhost:<port> tests/k6/token.js` (then `introspect.js`, `jwks.js`). Discard the first
   run after a server start, run at least twice, and report the range.
