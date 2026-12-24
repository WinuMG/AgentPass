# 12 — Final report

24 December 2026, for the handover on 10 January 2027.

## Decision: NO-GO today

**The product works. The release is not proven yet.** The brief allows "conditional go" only when all remaining limits are approved and
the CI checks pass. Today neither is true. It becomes **CONDITIONAL GO** when these are done:

| # | What | Who |
|---|---|---|
| 1 | Commit, push, and see CI turn green on GitHub (FA-18) | Owner |
| 2 | Decide on the missed speed target (FA-31), the conformance rule (FA-40) and `orjson` in the demo (FA-29) | Owner |
| 3 | Install the Helm chart once on a test cluster, or deliver with Docker Compose only and say so | Team |
| 4 | Rehearse the demo with a real phone and record the video | Owner |
| 5 | Approve and set the tag `v1.0.0` | Owner |

## Before and after

| | Before (`af5efa4`) | After |
|---|---|---|
| Start everything with Docker | Not possible | Works |
| Console on Kubernetes | Could not have worked | Fixed in the chart; not tried on a cluster |
| Known critical holes in the libraries of the server and the front ends | 3 | 0 |
| Allowed tool calls in the audit log | Missing | Recorded before the tool acts |
| Database or Redis down | Bare error 500 | A clear 503; works again by itself |
| Browser tests of the running system | None | 24, all passing |
| Client documents | Missing | Written |

## Issues

40 confirmed, each described in [11](11-fixes-and-changelog.md).

| Severity | Found | Fixed | Partly fixed | Open |
|---|---|---|---|---|
| P0 | 0 | 0 | 0 | 0 |
| P1 | 5 | 5 | 0 | 0 |
| P2 | 21 | 16 | 2 (FA-18, FA-21) | 3 (FA-29, FA-31, FA-40) |
| P3 | 14 | 13 | 0 | 1 (FA-38) |

## Readiness

| Area | State | More |
|---|---|---|
| Requirements | FR-01 to FR-17 done; FR-18 (optional) not built | [02](02-requirements-traceability.md) |
| Front ends | Ready | [03](03-frontend-audit.md) |
| API integration | Ready | [04](04-api-integration-audit.md) |
| Back end, code quality | Ready | [05](05-backend-architecture-audit.md) |
| Database, Redis | Ready; a full Redis gives a 500 (FA-38) | [06](06-database-redis-audit.md) |
| Security | No open Critical or High hole known in AgentPass; `orjson` in the demo needs approval | [07](07-security-audit.md) |
| Performance | **Target missed:** `/token` 2,985 requests a second, p99 164 ms instead of 20, on one laptop | [08](08-performance-audit.md) |
| Tests | All pass. Conformance: 1 of 35 modules fails on purpose, 4 need the owner's look | [09](09-testing-results.md) |
| Deployment | Compose ready. Kubernetes and CI on GitHub not proven | [10](10-deployment-readiness.md) |
| Documents | Written. The video is missing | [acceptance list](../acceptance.md) |

## Risks at the handover

- **The phone and the live AI** are the parts of the demo no test here covers. Gemini was overloaded once during the tests; have the video ready.
- **Lost phone, forgotten password:** AgentPass sends no email and has no recovery codes, so an admin must help.
- **The audit log grows for ever.** The client must decide how long to keep it.
- **The master key** cannot be replaced if lost: users with 2-step login would have to set it up again.

This report says what was found and tested. It is not a promise that nothing else is wrong.
