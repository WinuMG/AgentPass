# Architecture

AgentPass is a stateless Spring Boot identity server. Permanent data lives in PostgreSQL and short-lived
data (authorization codes, sessions, CIBA requests, rate-limit counters) lives in Redis with automatic expiry,
so several copies can run behind a load balancer. Browser sessions are stored by Spring Session in Redis. Each copy
keeps a few short in-memory caches (apps 30 s, public keys 60 s); a change is announced to every copy through Redis
pub/sub right after it is saved, so the others drop their copy at once.

```
User pages (React, served  --JSON API /api/*-----> AgentPass server (Java 21, Spring Boot)
  by the server itself)                              + OAuth endpoints /authorize, /token ...
Admin console (React) -------Admin API------------>   oauth, oidc, keys, authn, agents,
MediBot agent (Python) --token exchange, CIBA----->   delegation, ciba, audit, admin
        |                                                  |              |
        +--tool call + token--> MediBot MCP server --JWKS--+     PostgreSQL, Redis
```

## Server packages (package by feature)

| Package | Responsibility |
|---|---|
| `config` | Typed properties, security headers, CSRF, password encoder |
| `web` | Serves the React user pages (`index.html` for each page route), CSRF cookie, API error format |
| `oauth` | `/authorize`, `/token`, PKCE, grant types, `/revoke`, `/introspect`, `/register` |
| `oidc` | ID tokens, `/userinfo`, discovery documents |
| `keys` | Signing keys, `/jwks.json`, key rotation |
| `authn` | Password (Argon2id), passkeys, TOTP; JSON API `/api/auth/*`, `/api/account` |
| `agents` | Agent registry |
| `delegation` | Consents and Token Exchange (RFC 8693) |
| `ciba` | `/bc-authorize`, polling, approval page |
| `audit` | Append-only audit log |
| `admin` | Admin REST API for the console |

## User pages

Login, sign-up, account (and later consent, approval, passkeys, TOTP) are a React + TypeScript app in
`server/src/main/frontend`, built by Maven into `classpath:/static` and served by AgentPass on the same origin as
its API ([ADR 0003](adr/0003-react-user-pages.md)). The session lives in an `HttpOnly` cookie; CSRF uses the
`XSRF-TOKEN` cookie + `X-XSRF-TOKEN` header; the CSP `default-src 'self'` allows no inline code.

## Data

Schema: `server/src/main/resources/db/migration/V1__init.sql`. `audit_events` is enforced append-only by a
database trigger and has no foreign keys, so history survives deletions.
