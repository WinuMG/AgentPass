# Architecture

AgentPass is a stateless Spring Boot identity server. Permanent data lives in PostgreSQL and short-lived
data (authorization codes, sessions, CIBA requests, rate-limit counters) lives in Redis with automatic expiry,
so several copies can run behind a load balancer.

```
User (browser / phone) --login, consent, approve--> AgentPass server (Java 21, Spring Boot)
Admin console (React) -------Admin API------------>   oauth, oidc, keys, authn, agents,
MediBot agent (Python) --token exchange, CIBA----->   delegation, ciba, audit, admin
        |                                                  |              |
        +--tool call + token--> MediBot MCP server --JWKS--+     PostgreSQL, Redis
```

## Server packages (package by feature)

| Package | Responsibility |
|---|---|
| `config` | Typed properties, security headers, CSRF, password encoder |
| `oauth` | `/authorize`, `/token`, PKCE, grant types, `/revoke`, `/introspect`, `/register` |
| `oidc` | ID tokens, `/userinfo`, discovery documents |
| `keys` | Signing keys, `/jwks.json`, key rotation |
| `authn` | Password (Argon2id), passkeys, TOTP |
| `agents` | Agent registry |
| `delegation` | Consents and Token Exchange (RFC 8693) |
| `ciba` | `/bc-authorize`, polling, approval page |
| `audit` | Append-only audit log |
| `admin` | Admin REST API for the console |

## Data

Schema: `server/src/main/resources/db/migration/V1__init.sql`. `audit_events` is enforced append-only by a
database trigger and has no foreign keys, so history survives deletions.
