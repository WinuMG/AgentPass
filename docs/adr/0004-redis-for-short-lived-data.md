# ADR 0004: Keep short-lived security data in Redis, durable data in PostgreSQL

- Status: Accepted
- Date: 2026-12-03

## Context

Much of what an authorization server remembers lives seconds or minutes: one-time login codes (60 seconds), passkey
ceremonies, CIBA approval tickets (2 minutes), the ids of revoked access tokens until those tokens expire (at most
15 minutes), failed-login counters (15 minutes). Every request reads or changes some of it, and several server copies
must see the same values at once (a code used on one copy must be "used" on all of them).

## Decision

Short-lived data goes to Redis, always with a time to live, so Redis deletes it by itself:

| Key | What | Lives |
|---|---|---|
| `authcode:`, `authcode-used:` | one-time login codes; the marker that catches a code used twice | 60 s; 15 min |
| `passkey-reg:`, `passkey-login:`, `passkey-confirm:` | WebAuthn challenges | 5 min |
| `ciba:`, `ciba-request:`, `ciba-user:` | CIBA approval tickets (keyed by the SHA-256 of `auth_req_id`) | 2 min |
| `revoked-jti:`, `used-jti:` | deny-list of revoked access tokens; single-use tokens already used | until the token's `exp` |
| `revoked-consent:`, `consent-ok:` | revoked consents (checked on every agent token); a short cache of open ones | until the consent would have ended; 30 s |
| rate-limit counters (`FixedWindowCounter`) | failed logins per email and IP, self-registrations per IP | the window |

Users, apps, agents, consents, refresh-token families, signing keys and the audit log stay in PostgreSQL. Secrets
are never stored as given: codes, tickets and token ids are stored as SHA-256 hashes wherever the value itself is a
bearer secret. Changes that must not interleave (CIBA approve vs. poll vs. collect) are one Lua script each.

## Why

- Redis gives atomic "use once" operations (`GETDEL`, Lua) and expiry for free; in PostgreSQL every short-lived row
  would need a cleanup job and would add write load to the database that also holds the audit log.
- All server copies share it, so a code, a revocation or a rate limit works the same on every copy.
- The data is useless after a few minutes, so losing it has a small, known cost (below).

## Consequences

- Redis is required: while it is down, logins, `/token` and `/introspect` fail (health shows it). They fail closed:
  a token is never accepted because the deny-list could not be read.
- If Redis loses its data (restart without persistence), open logins and CIBA approvals must start again, and, more
  importantly, the deny-list is lost: a revoked access token would work again until it expires (at most 15 minutes;
  agent tokens 5). Production Redis must therefore keep its data across restarts (AOF persistence), and access tokens
  stay short (ADR 0002).
- Times are taken from the server's clock, not from Redis, so tests can move time with a test clock.
