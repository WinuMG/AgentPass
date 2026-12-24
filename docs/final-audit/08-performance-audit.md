# 08 — Performance

| Target | Result | Status |
|---|---|---|
| `/token`: 3,000 requests a second | 2,985 a second, no errors, on one laptop that also ran the load tool and the database | Just missed |
| `/token`: p99 under 20 ms | **164 ms** (median 3.3 ms) | CONFIRMED ISSUE, open: [FA-31](11-fixes-and-changelog.md#fa-31) |

All numbers, the laptop and the method: [`tests/k6/RESULTS.md`](../../tests/k6/RESULTS.md).

- **Compared with the [earlier review](../review/system-hardening/03-performance-optimization.md)** (2,942 to 2,983 a second, p99 between 116
  and 413 ms on the same laptop): the changes of this audit did not make it slower.
- **What was not done:** writing audit rows later, in the background, would shorten the wait. The owner decided against it, because a crash
  could then lose the trace of a token. Password hashing and token checks were not weakened either.
- **Memory:** the server used 605 MB in its container after the browser tests.
- **Slow database queries, indexes, connection pool:** [06](06-database-redis-audit.md). **Size of the pages:** [03](03-frontend-audit.md).

**Not measured:** a real server, several copies under load, a test of many hours.
