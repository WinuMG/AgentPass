# Database schema

PostgreSQL 16. Flyway creates and updates the schema when the server starts, from
[`server/src/main/resources/db/migration`](../server/src/main/resources/db/migration) (`V1` to `V19`). A migration that
has run anywhere is never edited; a change is always a new file. Short-lived data (login codes, sessions, approvals,
limits) is in Redis, not here ([ADR 0004](adr/0004-redis-for-short-lived-data.md)).

**No secret is stored in a readable form:** passwords are Argon2id hashes, app secrets and refresh tokens are SHA-256
hashes, and private signing keys and 2-step secrets are AES-256-GCM encrypted with `AGENTPASS_MASTER_KEY`.

```
users ──< passkeys            clients ──1 agents >── users (owner)
  │ ├──1 totp_secrets            │           │
  │ ├──< app_consents >──────────┤           │
  │ ├──< refresh_tokens >────────┘           │
  │ └──< consents >──────────────────────────┘
users ──< user_roles          agents ──< agent_policies >── policies
                              agents ──1 agent_quotas
signing_keys      audit_events (no links on purpose: history survives deletions)
```

| Table | What one row is | Rules the database itself keeps |
|---|---|---|
| `users` | One account: `email`, `password_hash` (empty for passkey-only), `disabled` (`is_admin` is only still written for version 1.0) | One account per email, upper or lower case alike |
| `passkeys` | One passkey: public key, `name`, `sign_count`, sync flags | `credential_id` is unique; removed with the user |
| `totp_secrets` | 2-step login of one user: encrypted secret, `last_used_step` so a code works once | One per user; removed with the user |
| `clients` | One app: `type`, `secret_hash`, `redirect_uris`, `allowed_scopes`, `grant_types`, `require_pkce`, `dynamic` (registered itself) | A confidential app has a secret; public and self-registered apps always use PKCE |
| `agents` | One AI agent, on top of its own `clients` row: owner, `allowed_scopes`, `risky_scopes`, `allowed_resources`, `status`, `auth_generation`, `expires_at` | `auth_generation` is in every token of the agent; suspending adds 1, so older tokens never work again. Risky scopes are a part of the allowed ones; every agent has an end date; the owner cannot be deleted first |
| `consents` | What a user allowed an agent, until when, `revoked_at` | At most one open consent per user and agent; it ends after it starts |
| `app_consents` | What a user allowed an ordinary app | One per user and app |
| `refresh_tokens` | One refresh token: hash, `family_id` (one login), `parent_id`, `used_at`, `revoked_at`, `resource`, and the access token given with it | The hash is unique; removed with the user or the app |
| `signing_keys` | One signing key: encrypted private part, public part, `status` next, active or retired | At most one `next` and one `active` key |
| `user_roles` | One role of one account: ADMIN, DEVELOPER or AUDITOR, who gave it and when | Removed with the user |
| `policies` | One rule: `type`, its settings in `config`, `applies_to_all`, `enabled`, `version`, `retired_at` | One of three types. Never deleted, only retired, because the audit log names it. `applies_to_all` is a column of its own: a policy that loses its last agent does not suddenly count for all |
| `agent_policies` | One policy is for one agent | Removed with the agent |
| `agent_quotas` | The limit of one agent: `enabled`, `per_minute_limit`, `version`. No row: the default of the settings | 1 to 10,000 calls a minute; removed with the agent |
| `audit_events` | One security event: time, type, user, agent, client, scopes, IP, result, details, `correlation_id` | A trigger refuses UPDATE, DELETE and TRUNCATE |

Rows that go away by themselves: refresh tokens whose family ended more than a day ago (every night, 03:45 server time)
and retired signing keys once every token they signed has expired (03:15). Nothing else is deleted, and the audit log never
is ([known limitations](known-limitations.md)).

To look at the real thing: `docker compose -f deploy/docker-compose.yml exec postgres psql -U agentpass -c '\d+ agents'`.
