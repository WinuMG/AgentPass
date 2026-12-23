# 03 — Performance optimization

All numbers here were measured on one laptop, under the conditions below. They are real measurements, including
the ones that show the target is not met. Raw k6 summaries were kept outside the repository (they contain nothing
secret, but they are large); the figures below are copied from them.

## Test conditions

| Item | Value |
|---|---|
| Machine | Intel Core i7-13620H (10 cores / 16 threads), 15.6 GB RAM, Windows 11 |
| Server | Packaged jar, `java -Xms1g -Xmx1g -jar agentpass.jar --spring.profiles.active=dev`, OpenJDK 21.0.13, virtual threads on |
| Storage | PostgreSQL 16.15 and Redis 7.4 in Docker Desktop 29.2 (WSL 2), from `deploy/docker-compose.yml`; a separate database `agentpass_bench`, Redis database 5 |
| Load generator | k6 v2.3.0 on the same laptop, `tests/k6/*.js` unchanged: open model (constant arrival rate), 30 s warm-up at 500 req/s (not counted), then **3,000 req/s for 60 s** |
| Workload | `/token`: `client_credentials` for the `bench` client (client check, ES256 signing, one durable audit row). `/introspect`: one valid token, trusted API `medibot-mcp`. `/jwks.json`: public keys |
| Noise | Other containers of an unrelated project were running; one of them was restarting in a loop. Run-to-run spread is therefore large: every configuration was run at least twice and ranges are given |

The first run after a server start includes JIT warm-up beyond k6's 30 s; it is listed separately where it differs.

## PERF-01 — `/token` waited for database connections (Medium, confirmed and fixed)

| Field | Detail |
|---|---|
| Files / methods | `audit/AuditService.record` (line 59: autocommit fast path); `application.yml` (`spring.datasource.hikari.maximum-pool-size: ${DB_POOL_SIZE:20}`) |
| Root cause | Each `/token` writes one audit row and must hold a database connection to do it. The row was written through a JPA `TransactionTemplate` (begin, insert, commit: three round trips plus session set-up) with a pool of 10 connections. Metrics during the baseline run: 10 of 10 connections busy, **1,983 requests waiting** for one, average wait **0.79 s**; the JVM used 13% CPU while the whole machine was at 92% (database commits in Docker/WSL). |
| Improved | When the caller has no transaction (the token endpoints), the row is one `INSERT` in autocommit mode: a transaction of its own, durable when it returns — the same guarantee as before, one round trip. Inside a caller's transaction nothing changes. The pool size was then **chosen by measurement** (10, 20, 30; table below): 20. Tests keep 10. |
| Security | Unchanged: the audit row is still written synchronously and durably before the answer (decision of the project owner: no asynchronous or batched audit). |
| Regression tests | `AuditServiceTest.withoutACallerTransactionTheRowIsOneAutocommitInsertAndIsCountedAtOnce`, `AuditTrailTest`, all token tests. |

### `/token` at 3,000 req/s offered (60 s each)

| Configuration | Runs | Achieved req/s | Median | p95 | p99 | Errors |
|---|---|---|---|---|---|---|
| **Before**: old code, pool 10 | 2 | 1,641 – 1,736 | 0.94 – 1.01 s | 1.83 – 2.21 s | 5.07 – 8.31 s | 0 |
| Old code, pool 20 (to separate the two effects) | 3 | 2,396 – 2,635 | 0.54 – 0.71 s | 1.15 – 1.44 s | 1.59 – 1.88 s | 0 |
| New code, pool 10 (warm) | 2 | 2,847 – 2,904 | 60 – 247 ms | 0.68 – 0.86 s | 0.95 – 1.10 s | 0 – 1 request |
| New code, pool 10 (first run after start) | 1 | 2,049 | 877 ms | 1.96 s | 3.17 s | 1.8% |
| **After**: new code, pool 20 | 4 | 2,942 – 2,983 | **3.4 – 4.9 ms** | 38 – 207 ms | **116 – 413 ms** | 0 |
| New code, pool 30 | 3 | 2,882 – 2,989 | 3.8 – 5.4 ms | 29 – 186 ms | 80 – 396 ms | 0 – 2 requests |

Reading the table: a bigger pool alone raised throughput (old code, pool 20), but requests still queued for
almost a second. The one-round-trip audit insert removed most of the queueing: the median fell from about 0.7 s to
about 4 ms. Pool 30 was no better than 20 (the database itself becomes the limit), and 20 keeps two server copies
at 40 of PostgreSQL's default 100 connections.

The 1.8% errors in the first pool-10 run are requests that could not get a connection within the new 3-second
limit (REL-02): before, such requests waited up to 11 s and then succeeded. Failing fast during overload is the
intended behaviour; with pool 20 no request failed.

**NFR (3,000 req/s with p99 < 20 ms): not met on this laptop.** Throughput is now at the target (≈2,950–2,980 of
3,000 req/s, the rest dropped by k6 when all its virtual users were busy), the median is ~4 ms and p90 is 14–124 ms,
but p99 is 116–413 ms. Root cause: every token commits one row to PostgreSQL, and PostgreSQL here runs in Docker
Desktop's WSL 2 virtual machine on a laptop that is also running the load generator and other containers. Making
the audit write asynchronous would likely reach the target but would weaken audit durability, which the owner
declined. On dedicated hardware with a native PostgreSQL the result may differ; it was not measured.

## PERF-02 — Missing indexes on `refresh_tokens` and `consents` (Medium, confirmed and fixed)

| Field | Detail |
|---|---|
| File | new `server/src/main/resources/db/migration/V14__lookup_indexes.sql` (V1–V13 untouched) |
| Root cause | Lookups and deletes by user, by user + app, by app, by parent row and by expiry had no index; `ix_consents_user_agent` starts with `user_id`, so it cannot serve "all consents of an agent". |
| Indexes | `ix_refresh_tokens_user_client (user_id, client_id)`, `ix_refresh_tokens_client (client_id)`, `ix_refresh_tokens_parent (parent_id)`, `ix_refresh_tokens_expires_at (expires_at)`, `ix_consents_agent (agent_id)`, all `IF NOT EXISTS` |
| Migration | Applied cleanly on the existing benchmark database (V13 → V14 in 0.07 s); the old jar still starts on V14 (Flyway warns that the schema is newer and continues). A plain `CREATE INDEX` blocks writes to the table while it runs: with millions of refresh-token rows, upgrade in a quiet hour |

Measured with `EXPLAIN (ANALYZE)` on a throw-away database with **500,000** refresh-token rows (20,000 users,
50 apps, one third revoked, expiry spread over ±30 days):

| Query (code path) | Before | After |
|---|---|---|
| Live access tokens of a user (`findLiveAccessTokensOfUser`: admin disables a user) | Parallel seq scan, **39.9 ms** | Index scan, **0.73 ms** |
| Open tokens of a user at one app (`revokeAllForUserAndClient`: consent revoked) | Parallel seq scan, **29.1 ms** | Index scan, **0.056 ms** |
| All rows of one app (cascade when an app is deleted; 2% of rows) | Seq scan, 27.9 ms | Bitmap index scan, 29.2 ms (no gain at this share) |
| Expired rows, `LIMIT 1000` (purge job) | Seq scan, 0.7 ms | Seq scan, 1.0 ms (half the rows match; the planner rightly keeps the scan) |
| `DELETE` 1,000 expired rows (foreign key `parent_id ON DELETE SET NULL`) | **43,334 ms** (trigger 43,318 ms) | **28.7 ms** (trigger 5.0 ms) |

The last line matters most: without the `parent_id` index every deleted row makes PostgreSQL scan the whole table
for children. This made the new clean-up job (REL-04), and deleting a user or an app with many tokens, very slow.

## Key cache reload (same fix as REL-05, not counted twice)

See REL-05 (file 04). Besides avoiding virtual-thread pinning, requests now keep using the current keys while one
thread reloads, instead of queueing behind the database read. `/jwks.json` and token verification are unchanged in
the benchmark (below), as expected: reloads happen once a minute.

## Other endpoints at 3,000 req/s (no code change targeted them)

| Endpoint | Before (1 run) | After (pool 10 / pool 20) | Errors |
|---|---|---|---|
| `/introspect` | 2,997 req/s, median 3.3 ms, p95 18.2 ms, p99 **38.0 ms** | 3,000 / 2,993 req/s, median 1.6 / 3.3 ms, p95 4.7 / 15.8 ms, p99 **11.0 / 35.8 ms** | 0 |
| `/jwks.json` | 3,000 req/s, p99 **1.0 ms** | 3,000 req/s, p99 **1.0 / 1.5 ms** | 0 |

`/jwks.json` meets the latency target in every run. `/introspect` met it in one of two runs; the spread between
the two "after" runs is larger than the difference to "before", so no improvement is claimed for it. (A third
`/introspect` run was discarded: the laptop paused for 24 minutes in the middle of it.)

## Looked at, not changed

| Item | Finding |
|---|---|
| Audit page (`/admin/api/audit`) | Uses `count(*)` plus `OFFSET` paging. Fine at today's sizes; at millions of rows, keyset paging ("rows older than this id") would be faster. Recommendation only: it changes the API's paging contract. |
| N+1 queries | None found on the hot paths; list pages load agent ids in one `IN (...)` query (`AgentRepository.findAgentClientIds`). |
| Repeated JWT processing | The verifier builds its Nimbus processor once; only a test-only overload builds one per call (CQ-05). |
| MediBot / MCP | One `httpx.AsyncClient` per process in the agent; the MCP server opens a client per introspection call (only for sensitive tools; a few calls per chat). Not changed. |
| Frontend bundle size | User pages 301.8 kB JS (93.7 kB gzip), console 316.5 kB (96.1 kB gzip), unchanged in practice (+0.2 kB in the console for three labels). |
