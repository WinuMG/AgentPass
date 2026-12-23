# 05 — Code quality and refactoring

The code base was already in good shape before this review: Checkstyle and SpotBugs ran clean in `mvnw verify`
(0 violations, 0 bugs), line coverage was 94.0%, classes are small and single-purpose, and comments explain *why*.
Refactoring was therefore limited to what the fixes needed and to confirmed dead code. Nothing was rewritten for
style alone.

| ID | Title | Severity | Status |
|---|---|---|---|
| CQ-01 | Unused private method `TokenExchangeHandler.invalidGrant` | Low | Confirmed and fixed |
| CQ-02 | The same "lock the session mutex, read, remove" pattern in four controllers | Low | Confirmed and fixed |
| CQ-03 | Hard-coded values that operators may need to change | Low | Confirmed and fixed |
| CQ-04 | Package cycle between the feature packages | Low | Accepted limitation |
| CQ-05 | `AccessTokenVerifier.verify(token, audience)` builds a new processor per call | Informational | Accepted limitation |
| CQ-06 | `TokenController` asks `agentOf(client)` up to twice in one request | Informational | Accepted limitation |
| CQ-07 | Frontend: hooks, effects and fetches | Informational | No defect found |

---

## CQ-01 — Unused private method

`delegation/TokenExchangeHandler.invalidGrant(...)` had no caller (searched the whole code base; the compiler confirms it after removal).
Removed. Behaviour unchanged: the full test suite passes (08).

## CQ-02 — Repeated session-mutex blocks

**Before:** `MfaController`, `TotpSetupController`, `ConsentController` and `PasskeyApprovalConfirmation` each wrapped
their work in `synchronized (WebUtils.getSessionMutex(session)) { ... }`. Besides not working across server copies
(SEC-03), this repeated the same low-level concurrency code four times.

**After:**
- Where the guarded value is one-time (consent "Allow", passkey confirmation), one reusable component,
  `web/OneTimeClaims`, does the claim (`SET NX` in Redis). DRY and Single Responsibility: callers say *what* must
  happen once, not *how* to lock.
- Where the lock only protected a per-session attempt counter (`MfaController`, `TotpSetupController`), the block was
  removed: the bound that really limits guessing is the existing per-account Redis counter (`LoginRateLimiter`,
  atomic, shared by every copy). A comment at each place says so. Under heavy concurrency the per-session counter
  may undercount, which is harmless because the Redis limit still applies.

**Tests:** `TotpFlowTest` (18, including `twoParallelLoginsWithOneCodeLetOnlyOneIn`), `ConsentRetryTest` (4),
`ApprovalConfirmationClaimTest` (6).

## CQ-03 — Hard-coded values made configurable

| Setting | Default | Why it may change |
|---|---|---|
| `agentpass.client-auth-max-failures` | 50 per IP per 15 min | Large NATs may need a higher value |
| `agentpass.refresh-token-purge-cron` | `0 45 3 * * *` | Quiet hours differ; `-` turns it off (tests do) |
| `spring.data.redis.timeout` / `connect-timeout` | 2 s / 1 s | Slow networks |
| `spring.datasource.hikari.connection-timeout` | 3000 ms | Slow networks |
| `spring.session.timeout` | 30 min | Session policy |

All have safe defaults, so no deployment must set them.

## CQ-04 — Package cycle (accepted limitation)

`jdeps` on the compiled classes shows one strongly connected group of 11 packages (`admin`, `agents`, `authn`,
`authn.passkey`, `authn.totp`, `ciba`, `config`, `consents`, `delegation`, `keys`, `oauth`). Two causes:

1. `config` holds both shared settings (`AgentPassProperties`, `ResourceServers`, used by every feature) and wiring
   that uses features (`DevDataLoader`, `SecurityConfig`).
2. The token endpoint (`oauth.TokenController`) dispatches to the grant handlers in `ciba` and `delegation`, which in
   turn use `oauth` types (`Client`, `TokenService`); `agents` ↔ `admin` ↔ `consents` reference each other similarly.

Even with `config` removed the cycle remains between 8 feature packages. Breaking it means moving many classes
between packages or adding interfaces only to invert dependencies — a large change with no user-visible benefit and
risk to a security-critical code base two weeks before hand-over. **This review added no new cycle**: the only new
package edge is `keys → web`, and `web` depends on no feature package. Recommended later: move the shared settings
into a `settings` package and give `oauth` a small `GrantHandler` interface that `ciba`/`delegation` implement.

## CQ-05 — Per-call processor in `verify(token, audience)`

The two-argument overload builds a Nimbus `JWTProcessor` per call. Its only callers are tests; the hot path uses the
one-argument `verify` with a processor built once. Kept as tested public API; not a production cost.

## CQ-06 — Repeated `agentOf` lookups in `TokenController`

The code-flow path asks `agents.agentOf(clientId)` twice (refresh-token decision, audit row). For ordinary apps the
second answer comes from memory (`AgentAccess` caches "not an agent"); for agents it is one extra primary-key read.
Kept for readability; the benchmark uses a non-agent client, so it does not exercise the agent case. Not measured separately.

## CQ-07 — Frontends

Both React apps (`server/src/main/frontend`, `console`) were reviewed for effects without clean-up, stale answers
overwriting newer ones, repeated fetches and missing loading states. The effects that load data use a cancellation guard (an
`ignore`/`cancelled` flag or an `AbortController`), and both apps pass lint, type checks and their tests. This was a
targeted review, not a line-by-line audit of every component. No defect was confirmed, so no UI code was
changed (only three new labels in `console/src/api/audit.ts` for audit event names that the console could not name
yet: `authorization_code.reuse_detected`, `client.registered`, and the new `client.auth_rate_limited`).
