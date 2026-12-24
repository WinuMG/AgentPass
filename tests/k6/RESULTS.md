# Load test results

Measured on 24 December 2026 with the scripts in this folder.

| Endpoint | Sent | Answered a second | Median | p95 | p99 | Errors | Target: 3,000 a second, p99 under 20 ms |
|---|---|---|---|---|---|---|---|
| `POST /token` (client credentials) | 3,000/s | 2,985 | 3.3 ms | 61 ms | **164 ms** | 0 | **Missed**: the slowest 1% take too long, and 977 of 180,000 requests could not be sent in time |
| `POST /introspect` | 3,000/s | 3,000 | 2.6 ms | 9.8 ms | 19.7 ms | 0 | Met, narrowly |
| `GET /jwks.json` | 3,000/s | 3,000 | under 0.5 ms | 0.6 ms | 1.0 ms | 0 | Met |

Each test: 30 seconds of warm-up at 500 a second, which is not counted, then 60 seconds at 3,000 a second.

**Where:** one laptop. Intel Core i7-13620H (16 threads), 16 GB memory, Windows 11. AgentPass ran from its jar with Java 21 and 1 GB of
memory; PostgreSQL 16 and Redis 7 in Docker; k6, Prometheus and Grafana on the same laptop, with other programs open. These parts
compete for the same processor and disk, so a real server will give other numbers. Measure there before promising any.

**Why `/token` is slower than the others:** every token waits until its audit row is safely written to the database. That is on purpose: no
token without a trace.

**Again:** start AgentPass with the `dev` profile on an empty database, then `k6 run -e BASE_URL=http://localhost:8080 tests/k6/token.js` from
the root of the repository. Earlier measurements: [hardening review](../../docs/review/system-hardening/03-performance-optimization.md).
