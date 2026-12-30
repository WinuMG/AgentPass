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

## Version 1.1

Measured on 31 December 2026 at 300 requests a second, a rate this laptop could hold that day with other programs open.

| Endpoint | Version | Median | p95 | p99 | Errors |
|---|---|---|---|---|---|
| `POST /token` | 1.0 | 5.4 ms | 12.3 ms | 29 ms | 0 |
| `POST /token` | 1.1 | 5.1 ms | 10.1 ms | 24 ms | 0 |
| `POST /introspect` | 1.0 | 4.5 ms | 8.9 ms | 19 ms | 0 |
| `POST /introspect` | 1.1 | 4.2 ms | 8.2 ms | 15 ms | 0 |
| `POST /internal/api/tool-authorizations` | 1.1 | 10.6 ms | 18.3 ms | **33 ms** | 0 |

The check before a tool (`tool-authorization.js`) misses the target of 20 ms at p99. At 1,000 a second the laptop could not keep up:
about 400 a second were answered, with a median of 638 ms, and 146 of 39,443 checks got no yes.

**Again:** start AgentPass with the `dev` profile on an empty database, then `k6 run -e BASE_URL=http://localhost:8080 tests/k6/token.js` from
the root of the repository. Earlier measurements: [hardening review](../../docs/review/system-hardening/03-performance-optimization.md).
