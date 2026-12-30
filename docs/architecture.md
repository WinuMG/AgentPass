# Architecture

AgentPass is one Spring Boot program, run in as many copies as needed. It keeps nothing important in its own memory:
lasting data is in PostgreSQL, and data that lives for seconds or minutes (sessions, login codes, approvals, limits) is in
Redis, where it disappears by itself ([ADR 0004](adr/0004-redis-for-short-lived-data.md)).

```mermaid
flowchart LR
  person([Person]) -->|login, consent, approvals| pages
  admin([Admin]) --> console
  subgraph same["one https address"]
    pages["User pages<br/>React"] --> ap
    console["Admin console<br/>React, /console"] -->|/admin/api| ap
    ap["AgentPass<br/>Java 21, Spring Boot<br/>1 or more copies"]
  end
  apps["Your apps"] -->|OpenID Connect| ap
  medibot["MediBot agent<br/>Python, LangGraph"] -->|token exchange, CIBA| ap
  medibot -->|tool call + one small token| mcp["MCP tool server<br/>Python"]
  mcp -->|may this tool act now?| ap
  ap --> pg[(PostgreSQL)]
  ap --> redis[(Redis)]
```

MediBot and its tool server are the demo of an AI agent and an API that trust AgentPass. The AI never decides what is
allowed: AgentPass decides which token it gets, and is asked once more right before every tool acts
([ADR 0007](adr/0007-check-every-tool-call.md)).

## Server packages (one per feature)

| Package | What it does |
|---|---|
| `oauth` | `/authorize`, `/token` (one handler per grant type), PKCE, refresh token families, `/revoke`, `/introspect`, `/register`, apps |
| `oidc` | ID tokens, `/userinfo`, the two discovery documents |
| `keys` | Signing keys (encrypted at rest), `/jwks.json`, the daily rotation |
| `authn` | Sign-up, passwords (Argon2id), passkeys, 2-step login (TOTP), sessions, login limits, account pages' API |
| `agents` | AI agents: owner, allowed and risky scopes, end date, suspend (ends every token and approval the agent holds, [ADR 0008](adr/0008-agent-generation.md)) |
| `consents` | What a user allowed an agent, for how long, and taking it back |
| `delegation` | Token exchange (RFC 8693): which scopes an agent really gets |
| `admission` | "May this tool act now?": asked by the tool server before every action; counts the calls of each agent ([ADR 0009](adr/0009-agent-limits.md)) |
| `policy` | The rules of administrators: forbidden permissions, allowed hours, actions a person must approve |
| `roles` | Administrator, developer, auditor, and what each may do ([ADR 0006](adr/0006-console-roles.md)) |
| `ciba` | Human approval: `/bc-authorize`, the approval pages' API, polling, single-use payment tokens |
| `audit` | The append-only audit log and its search |
| `admin` | The API behind the console (`/admin/api`), for people with a role and a passkey or 2-step login; every address names the permission it needs |
| `config` | Settings, security headers, CSRF, session and Redis set-up |
| `web` | What every feature shares: error format, request ids, limits, one-time markers, answers during an outage |

Each feature has thin controllers, services with the rules, and repositories. `web` knows no other package, and `audit` knows
only `web`. `oauth`, `agents`, `consents` and `ciba` do know each other: they are one subject, split by feature and not by
layer.

## The three flows

**A person logs in to an app** (OAuth 2.1 code flow). App → `/authorize` → login page → consent page → back to the app with a
code that works once, for 60 seconds, and only for the app that started the login (PKCE) → `/token` → access token (15 minutes), ID token and a
refresh token that changes at every use.

**An agent acts for a person** (RFC 8693). MediBot sends the user's token and its own to `/token` and gets a new token for one
tool, for at most 5 minutes. Its scopes are only those that the request, the agent, the user's consent and the API all allow.
The token names both: `sub` is the user, `act.sub` is the agent.

**An agent asks before something risky** (CIBA). MediBot sends the exact order, amount and payee to `/bc-authorize`. The user
reads them on their phone and confirms with a passkey. MediBot then gets a token for exactly that payment, which the tool
server uses up with its question to AgentPass, right before it pays.

**The check before every tool** ([ADR 0007](adr/0007-check-every-tool-call.md)). The tool server sends the token, the
name of the tool and what it is about to do. AgentPass checks in this order, and the first no ends it:

1. The token is genuine and good at this moment: not cancelled, the consent is open, the person and the agent are active,
   and it is not from before the agent was suspended ([ADR 0008](adr/0008-agent-generation.md)).
2. The agent is not over its limit of calls a minute ([ADR 0009](adr/0009-agent-limits.md)).
3. The token has the permission for this tool.
4. No policy forbids it. A no always wins, also over an approval; no policy can give an agent more.
5. If a person must approve it: the token is an approval of exactly this action, and it was not used before.
6. The audit row is saved. Only then the answer is "allowed".

The playground in the console asks the same rules without doing anything.

## How it is kept safe

- **Single use** (codes, approvals, payment tokens, 2-step codes) is one atomic step in Redis or PostgreSQL, so two copies
  can never both accept the same thing.
- **Accountability.** A security change and its audit row are saved together or not at all. AgentPass answers a tool only
  after the row is saved, and without an answer the tool does nothing.
- **When PostgreSQL or Redis is down** the answer is `503`, never "allowed".
- **Caches.** Each copy remembers apps (30 seconds) and public keys (60 seconds); a change is announced to every copy through
  Redis pub/sub as soon as it is saved. That a consent is still open is remembered in Redis itself and dropped when it is
  revoked.

More: [threat model](threat-model.md), [database schema](database-schema.md), [API reference](api-reference.md).

## Pages

The user pages (`server/src/main/frontend`) are built into the server's jar and served by it
([ADR 0003](adr/0003-react-user-pages.md)). The console (`console/`) is its own small nginx image behind `/console` on the same
address, because the login cookie only works there. The session is an `HttpOnly` cookie, every change carries a CSRF header, and
the content security policy allows no inline code.
