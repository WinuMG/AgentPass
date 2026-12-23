# 06 — OOP, SOLID and design patterns

The brief asks to apply principles and patterns only where they solve a real problem. This file lists the places
where this review introduced one, and the places where a pattern was considered and *not* used.

## Introduced or changed

### OneTimeClaims — Single Responsibility, Dependency Inversion

| | |
|---|---|
| Original problem | Single-use steps (consent "Allow", passkey confirmation for a payment) used a JVM session lock (SEC-03): wrong across server copies, and the same lock code repeated. |
| Principle | Single Responsibility: "make something happen once in the whole cluster" is one job, now in one small class (`web/OneTimeClaims`, two methods: `claim`, `release`). Dependency Inversion in practice: the features depend on this small abstraction, not on Redis commands. |
| Simpler alternative considered | Keep `synchronized` and require sticky sessions. Rejected: it does not survive a restart or a rolling update, and the project owner chose shared sessions. |
| Benefit | One tested implementation, reusable for future one-time steps; fails closed on Redis errors. |
| Impact on behaviour | Same answers for a single request; the second of two simultaneous requests is refused, as on one server before. |
| Tests | `ApprovalConfirmationClaimTest`, `ConsentRetryTest`. |

### ClusterEvents — Observer (publish/subscribe)

| | |
|---|---|
| Original problem | Cached apps and keys changed on one copy stayed stale on the others for up to 60 s (SEC-06). |
| Pattern | Observer over Redis pub/sub: the evictors publish "app X changed" / "keys changed" after commit; every copy's subscribers act on it. Publishers do not know who listens (`ClientCacheEvictor`, `KeyRotationService` just publish). |
| Simpler alternative considered | Shorter cache lifetimes. Rejected: still a window, and more database reads on the `/token` hot path, which is already database-bound (03). |
| Benefit | Changes take effect everywhere at once; no Redis call on request paths; the old lifetimes remain the backstop. |
| Tests | `ClusterCacheEvictionTest`. |

### ClientAuthLimiter — Single Responsibility, composition

| | |
|---|---|
| Original problem | No limit on wrong app secrets (SEC-07). |
| Design | A separate collaborator injected into `ClientAuthenticator` (composition), rather than more code inside the authenticator. The authenticator decides *whether* credentials are wrong; the limiter decides *what that costs*. |
| Simpler alternative considered | Reuse `LoginRateLimiter` directly. Rejected: its keys and audit events are about people's logins; mixing would blur the audit log. The small shared counter (`FixedWindowCounter`) *is* reused. |
| Tests | `ClientAuthLimiterTest`, `ClientAuthRateLimitTest`, `ClientAuthenticatorTest`. |

### ClientAuthentication.Failed — polymorphism through a sealed result type

`ClientAuthentication` is a sealed interface with `Authenticated` and `Failed` records, matched with `switch`
patterns by every endpoint. "Too many attempts" was added as a field of `Failed` (with a 3-argument constructor
that keeps all existing callers unchanged), and `OAuthResponses.clientError` maps it to `429`. Open/Closed in
practice: no endpoint changed.

### Listener container as a managed bean — Dependency Injection

`ClusterEventsConfig` makes the Redis listener container a Spring bean instead of an object `ClusterEvents` built
itself, so its lifecycle follows the connection factory's (REL-06). A plain example of why construction belongs to
the container, not the user of a dependency.

## Existing patterns reviewed and kept

| Pattern | Where | Verdict |
|---|---|---|
| Strategy-like grant handlers | `TokenController` → `CibaTokenHandler`, `TokenExchangeHandler`, refresh/code/client-credentials paths | Correct and readable; a formal `GrantHandler` interface would only pay off together with the package restructuring in CQ-04. Not changed. |
| Repository | Spring Data repositories, `JdbcTemplate` for bulk/locking SQL | Correct. The new purge job uses `JdbcTemplate` because JPQL cannot express `FOR UPDATE SKIP LOCKED` with `LIMIT`. |
| State | CIBA ticket lifecycle (`pending → approved/denied → collected`) as one Lua script per transition | Atomic and correct; no class-per-state needed. |
| Chain of responsibility | Spring Security filter chain; `AuthorizeRequestValidator` ordered checks | Correct. |
| Template / afterCommit | `TransactionSynchronization` used for revocation marks, cache eviction, cluster events | Consistent; reused by the new code. |
| Facade | `AuditService.record` hides transaction rules and metrics | Kept; gained an autocommit fast path (03). |

## Not introduced, on purpose

- **Circuit breaker** for Redis/PostgreSQL: the server cannot work without them and must fail closed anyway; short
  timeouts (REL-02) give the same fast failure without a new dependency.
- **Factory** for tokens: one token format (ES256 JWT), built in one place (`TokenService`). Nothing to choose between.
- **Decorator/AOP** for rate limiting: explicit calls in the few places that need it are easier to audit.
