# 3. How to build it

The technical plan: what changes in the system, why, and the database and API design. Read it once in full before release 2. Later,
read the section that a work package names.

## 3.1 The finished system

```mermaid
flowchart TB
  visitor([Visitor]) --> site
  person([Person]) --> pages
  team([Company team]) --> console
  apps["Customer's apps<br/>and AI agents"] -->|SDK| ap
  subgraph www["www.agentpass.example"]
    site["Website and docs<br/>React, ready-made HTML"]
  end
  subgraph ws["acme.agentpass.example (one per company)"]
    pages["User pages<br/>React"] --> ap
    console["Console<br/>React"] --> ap
    ap["AgentPass server<br/>Java, 2 or more copies"]
  end
  site -->|create a workspace| ap
  ap --> pg[(PostgreSQL)]
  ap --> redis[(Redis)]
  ap -->|jobs| mail["Email service"]
  ap -->|jobs| hooks["Customer's webhooks"]
  ap <--> pay["Payment provider"]
```

**It stays one server program.** The new features become new packages beside the existing ones: `workspaces`, `mail`, `team`,
`apis`, `billing`, `webhooks`, `sso`. One person cannot run ten small services, and the current structure (one package per
feature) already keeps things apart.

## 3.2 Decisions

Write each one as a decision record in `docs/adr` when you build it. The last existing one is 0005.

| ADR | Decision | Why | What we give up |
|---|---|---|---|
| 0006 | Email goes through a table first (outbox), then SMTP | The email is saved together with the change, so none is lost, and any provider works | Up to 5 seconds later |
| 0007 | **One workspace per company, each with its own address, users and keys** | See 3.3 | Someone in two companies has two accounts |
| 0008 | All workspaces share one database; every row names its workspace, and PostgreSQL checks it again | One database to back up and update | A bug could cross the line, so there are three locks and a test for each endpoint |
| 0009 | One role per person per workspace, five fixed roles | Easy to understand and to test | No self-made roles |
| 0010 | Permissions, APIs and action types live in the database | A customer cannot wait for our next release | One more cached lookup |
| 0011 | Website in React Router with ready-made pages | The same tools as the other two front ends; search engines read plain HTML | Building it takes a little longer |
| 0012 | Payment provider behind one interface | The choice depends on the country of the company and may change | We use only what all providers offer |
| 0013 | Usage is counted from the audit log at night | Costs nothing on the login path, and there is one truth | Numbers are a day old |
| 0014 | Old audit rows are removed by whole months (partitions) | The rule "nobody can delete a row" stays in force | A month is the smallest step |
| 0015 | SAML with Spring Security's library, not our own code | Checking XML signatures by hand is a classic source of holes. This is the exception to ADR 0001 | One more dependency |

## 3.3 Workspaces

**The question:** does everybody share one big list of users, or does each company have its own?

| | One shared list | **A list per company (chosen)** |
|---|---|---|
| "Disable this user" in the console | Dangerous: it would lock them out of other companies | Works as it does today |
| Same email in two companies | One account; companies could compare users | Two accounts that know nothing of each other |
| Signing keys | One for all | One set per company: a token of one is useless in another |
| Change to the console | Large | Small |

**The console already fits.** Today it works on the same address as the login, because the cookie `AGENTPASS_SESSION` goes to that
host only. With one address per company, each company simply gets its own.

### How a request finds its workspace

```mermaid
sequenceDiagram
  participant B as Browser or app
  participant F as WorkspaceFilter
  participant S as Controllers and services
  participant D as PostgreSQL
  B->>F: https://acme.agentpass.example/token
  F->>F: Host "acme..." to workspace (cached 60 s)
  alt unknown address
    F-->>B: 404
  else suspended
    F-->>B: 403 with a plain page
  else found
    F->>S: WorkspaceContext = Acme
    S->>D: every query says workspace = Acme
    D->>D: checks the same rule again
    S-->>B: answer
    F->>F: clear the context
  end
```

- The new `WorkspaceFilter` runs right after `web/OutageAnswers` and **before** the session filter.
- `WorkspaceContext` holds the workspace for this request and is cleared in a `finally` block. Work handed to another thread, as
  `CibaNotifier` does, must be given the workspace explicitly.
- Two modes: `agentpass.workspaces.mode=single` (default: one workspace, `AGENTPASS_ISSUER`, exactly as today) and `multi`
  (`agentpass.workspaces.base-domain`). An installation of version 1 keeps working without new settings.
- Never build an address from the `Host` header itself. Look the host up, then use the address stored for that workspace.

### Three locks between companies

1. **The code:** Hibernate's `@TenantId` on each entity adds the workspace to JPA queries. It does not cover plain SQL, and there have been
   gaps in loading by id, so test `findById` before trusting it.
2. **Plain SQL by hand** in the five classes that use it: `audit/AuditQueries`, `audit/AuditService`, `consents/ConsentQueries`,
   `oauth/AppConsentStore`, `oauth/RefreshTokenPurgeJob`.
3. **PostgreSQL row-level security** refuses the wrong rows even if both are forgotten.

And one test that tries every endpoint with another workspace's data (3.13).

### What has to change in the code

| Where | Today | Change |
|---|---|---|
| Issuer | One setting, read by 7 classes: `oauth/TokenService`, `oauth/AccessTokenVerifier`, `oauth/AuthorizeRedirects`, `oauth/IntrospectionController`, `oidc/ServerMetadata`, `ciba/CibaNotifier`, `ciba/SkippedApprovalConfirmation`. The console's address is a second setting (`config/ConsoleSettings`) | Ask `WorkspaceContext.issuer()` |
| **Session** | Knows the user only | **Also store the workspace, and refuse the session on any other address.** All sessions share one Redis, so without this a cookie from Acme would log in at Beta |
| Login codes, approval requests, refresh tokens | Belong to an app | Also check the workspace when they are used |
| Signing keys | `KeyService` and `PublicKeySource` hold one set | One set per workspace, kept in a map with a size limit |
| Key job | Handles one set | For each active workspace, a few at a time |
| Passkeys | One `RelyingParty` in `config/WebAuthnConfig` | Made for the workspace's host. `JpaCredentialRepository` looks only in this workspace |
| Email uniqueness | `ux_users_email` | Unique inside a workspace. `UserRepository.findByEmailIgnoreCase` follows |
| Login limit | Redis key `login-fail:email:<email>` in `LoginRateLimiter` | Add the workspace, or failed logins at Acme block the same email at Beta. Limits per IP address stay shared |
| App ids | Chosen by the admin, unique everywhere | Made by the server for new apps, as agents already get theirs. Otherwise two companies fight over `web-app` |
| Caches | `ClientCache`, `PublicKeySource`, `ClusterEvents` | Messages also name the workspace |
| Trusted APIs | `AGENTPASS_INTROSPECTION_CLIENTS` | A field of the API in the database (3.5) |
| Helm | One host in `templates/ingress.yaml` | `*.agentpass.example` with a wildcard certificate |

## 3.4 Database

The next free migration number is **V16**. The numbers below show the order; take the next free one when you get there. Never edit a
migration that has run.

All SQL in this section was run on PostgreSQL 16 after `V1` to `V15`, with a few test rows, on 30 December 2026. It updates a version 1
database, refuses an agent whose owner is in another workspace, and keeps the log unchangeable. It has **not** been run with
the Java server or with a large database.

**Change in two steps.** While servers are replaced one by one, the old version still runs on the new database. So a release only
*adds*; the release after it *removes*. That is why `workspace_id` first gets a default value and loses it later.

### Release 1.1

```sql
-- V16__email_and_recovery.sql
-- Logins older than this moment are over (password changed or reset). Empty: no such moment.
ALTER TABLE users
    ADD COLUMN sessions_valid_from TIMESTAMPTZ,
    ADD COLUMN password_changed_at TIMESTAMPTZ;

-- One-time codes for people who lost their phone. Only a hash is kept.
CREATE TABLE recovery_codes (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    code_hash   CHAR(64)    NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    used_at     TIMESTAMPTZ,
    CONSTRAINT ux_recovery_codes UNIQUE (user_id, code_hash)
);

-- Emails waiting to be sent. Written in the same transaction as the change they tell about.
CREATE TABLE email_outbox (
    id                UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    template          VARCHAR(50)  NOT NULL,
    recipient         VARCHAR(320) NOT NULL,
    values_encrypted  BYTEA,                 -- may hold a link; emptied once sent
    status            VARCHAR(10)  NOT NULL DEFAULT 'waiting'
                      CHECK (status IN ('waiting', 'sent', 'failed')),
    tries             INT          NOT NULL DEFAULT 0,
    next_try_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_error        VARCHAR(200),
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    sent_at           TIMESTAMPTZ,
    CONSTRAINT ck_email_outbox_emptied CHECK (status = 'waiting' OR values_encrypted IS NULL)
);
CREATE INDEX ix_email_outbox_due ON email_outbox (next_try_at) WHERE status = 'waiting';
```

### Release 2

```sql
-- V17__workspaces.sql
CREATE TABLE workspaces (
    id             UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    slug           VARCHAR(40)  NOT NULL UNIQUE CHECK (slug ~ '^[a-z0-9][a-z0-9-]{1,38}[a-z0-9]$'),
    name           VARCHAR(100) NOT NULL,
    custom_host    VARCHAR(253) UNIQUE,
    status         VARCHAR(10)  NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'suspended', 'closing')),
    signup_policy  VARCHAR(10)  NOT NULL DEFAULT 'open' CHECK (signup_policy IN ('open', 'invited', 'closed')),
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    closes_at      TIMESTAMPTZ
);

-- Everything that exists today belongs to the first workspace.
INSERT INTO workspaces (id, slug, name) VALUES ('00000000-0000-0000-0000-000000000001', 'default', 'AgentPass');

ALTER TABLE users          ADD COLUMN workspace_id UUID NOT NULL DEFAULT '00000000-0000-0000-0000-000000000001' REFERENCES workspaces (id);
ALTER TABLE passkeys       ADD COLUMN workspace_id UUID NOT NULL DEFAULT '00000000-0000-0000-0000-000000000001' REFERENCES workspaces (id);
ALTER TABLE clients        ADD COLUMN workspace_id UUID NOT NULL DEFAULT '00000000-0000-0000-0000-000000000001' REFERENCES workspaces (id);
ALTER TABLE agents         ADD COLUMN workspace_id UUID NOT NULL DEFAULT '00000000-0000-0000-0000-000000000001' REFERENCES workspaces (id);
ALTER TABLE consents       ADD COLUMN workspace_id UUID NOT NULL DEFAULT '00000000-0000-0000-0000-000000000001' REFERENCES workspaces (id);
ALTER TABLE app_consents   ADD COLUMN workspace_id UUID NOT NULL DEFAULT '00000000-0000-0000-0000-000000000001' REFERENCES workspaces (id);
ALTER TABLE refresh_tokens ADD COLUMN workspace_id UUID NOT NULL DEFAULT '00000000-0000-0000-0000-000000000001' REFERENCES workspaces (id);
ALTER TABLE signing_keys   ADD COLUMN workspace_id UUID NOT NULL DEFAULT '00000000-0000-0000-0000-000000000001' REFERENCES workspaces (id);
ALTER TABLE email_outbox   ADD COLUMN workspace_id UUID NOT NULL DEFAULT '00000000-0000-0000-0000-000000000001' REFERENCES workspaces (id);
-- No link here, on purpose, as in V1: history outlives what it is about.
ALTER TABLE audit_events   ADD COLUMN workspace_id UUID NOT NULL DEFAULT '00000000-0000-0000-0000-000000000001';

-- One account per email, and one active and one next key, now inside each workspace.
DROP INDEX ux_users_email;
CREATE UNIQUE INDEX ux_users_email ON users (workspace_id, lower(email));
DROP INDEX ux_signing_keys_one_active;
CREATE UNIQUE INDEX ux_signing_keys_one_active ON signing_keys (workspace_id) WHERE status = 'active';
DROP INDEX ux_signing_keys_one_next;
CREATE UNIQUE INDEX ux_signing_keys_one_next ON signing_keys (workspace_id) WHERE status = 'next';

-- The database itself refuses to join two workspaces: an agent of Acme can never have an owner at Beta.
ALTER TABLE users   ADD CONSTRAINT ux_users_workspace   UNIQUE (workspace_id, id);
ALTER TABLE clients ADD CONSTRAINT ux_clients_workspace UNIQUE (workspace_id, id);
ALTER TABLE agents  ADD CONSTRAINT ux_agents_workspace  UNIQUE (workspace_id, id);
ALTER TABLE passkeys       ADD CONSTRAINT fk_passkeys_ws_user  FOREIGN KEY (workspace_id, user_id)       REFERENCES users (workspace_id, id);
ALTER TABLE agents         ADD CONSTRAINT fk_agents_ws_owner   FOREIGN KEY (workspace_id, owner_user_id) REFERENCES users (workspace_id, id);
ALTER TABLE agents         ADD CONSTRAINT fk_agents_ws_client  FOREIGN KEY (workspace_id, client_id)     REFERENCES clients (workspace_id, id);
ALTER TABLE consents       ADD CONSTRAINT fk_consents_ws_user  FOREIGN KEY (workspace_id, user_id)       REFERENCES users (workspace_id, id);
ALTER TABLE consents       ADD CONSTRAINT fk_consents_ws_agent FOREIGN KEY (workspace_id, agent_id)      REFERENCES agents (workspace_id, id);
ALTER TABLE app_consents   ADD CONSTRAINT fk_app_consents_ws_user   FOREIGN KEY (workspace_id, user_id)   REFERENCES users (workspace_id, id);
ALTER TABLE app_consents   ADD CONSTRAINT fk_app_consents_ws_client FOREIGN KEY (workspace_id, client_id) REFERENCES clients (workspace_id, id);
ALTER TABLE refresh_tokens ADD CONSTRAINT fk_refresh_ws_user   FOREIGN KEY (workspace_id, user_id)       REFERENCES users (workspace_id, id);
ALTER TABLE refresh_tokens ADD CONSTRAINT fk_refresh_ws_client FOREIGN KEY (workspace_id, client_id)     REFERENCES clients (workspace_id, id);

CREATE INDEX ix_audit_events_workspace ON audit_events (workspace_id, time DESC);
```

`totp_secrets` and `recovery_codes` get no column: they are only ever read through their user.

```sql
-- V18__roles_and_invitations.sql
ALTER TABLE users
    ADD COLUMN role VARCHAR(10) CHECK (role IN ('owner', 'admin', 'developer', 'support', 'auditor'));
-- Every admin of version 1 keeps their rights; the oldest becomes the owner.
UPDATE users SET role = 'admin' WHERE is_admin;
UPDATE users SET role = 'owner'
WHERE id = (SELECT id FROM users WHERE is_admin AND NOT disabled ORDER BY created_at, id LIMIT 1);

CREATE TABLE invitations (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID         NOT NULL REFERENCES workspaces (id),
    email        VARCHAR(320) NOT NULL,
    role         VARCHAR(10)  CHECK (role IN ('owner', 'admin', 'developer', 'support', 'auditor')), -- empty: ordinary user
    token_hash   CHAR(64)     NOT NULL UNIQUE,
    invited_by   UUID         NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at   TIMESTAMPTZ  NOT NULL,
    accepted_at  TIMESTAMPTZ,
    revoked_at   TIMESTAMPTZ
);
CREATE UNIQUE INDEX ux_invitations_open ON invitations (workspace_id, lower(email))
    WHERE accepted_at IS NULL AND revoked_at IS NULL;

-- V19__apis_and_actions.sql
CREATE TABLE apis (
    id             UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id   UUID         NOT NULL REFERENCES workspaces (id),
    uri            VARCHAR(500) NOT NULL,          -- the token's "aud"
    name           VARCHAR(100) NOT NULL,
    client_id      VARCHAR(100),                   -- the app this API logs in with
    may_introspect BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE (workspace_id, uri),
    UNIQUE (workspace_id, id),
    FOREIGN KEY (workspace_id, client_id) REFERENCES clients (workspace_id, id)
);

-- What a person approves: a sentence with typed values, e.g. 'Pay {currency} {amount} to {payee}'.
CREATE TABLE action_types (
    workspace_id UUID         NOT NULL REFERENCES workspaces (id),
    name         VARCHAR(50)  NOT NULL CHECK (name ~ '^[a-z][a-z0-9_]*$'),
    sentence     VARCHAR(200) NOT NULL,
    fields       JSONB        NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (workspace_id, name)
);

CREATE TABLE api_scopes (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID         NOT NULL,
    api_id       UUID         NOT NULL,
    name         VARCHAR(100) NOT NULL
                 CHECK (name ~ '^[a-z][a-z0-9_.:-]*$' AND name NOT IN ('openid', 'profile', 'email')),
    description  VARCHAR(200) NOT NULL,            -- what people read on the consent page
    risky        BOOLEAN      NOT NULL DEFAULT FALSE,
    action_type  VARCHAR(50),
    UNIQUE (workspace_id, name),
    FOREIGN KEY (workspace_id, api_id) REFERENCES apis (workspace_id, id),
    FOREIGN KEY (workspace_id, action_type) REFERENCES action_types (workspace_id, name),
    CHECK (action_type IS NULL OR risky)
);
```

A scope belongs to exactly one API, and its name is unique in the workspace, because a consent stores only the name.

The third lock comes in its own migration, once every server runs the new version:

```sql
-- V20__workspace_row_security.sql
-- Repeat for: passkeys, clients, agents, consents, app_consents, refresh_tokens, signing_keys, audit_events,
-- invitations, apis, action_types, api_scopes. (The last four have no default to drop.)
-- Not for workspaces and email_outbox: the host lookup and the email job must see every workspace.
ALTER TABLE users ALTER COLUMN workspace_id DROP DEFAULT;
ALTER TABLE users ENABLE ROW LEVEL SECURITY;
ALTER TABLE users FORCE ROW LEVEL SECURITY;
CREATE POLICY own_workspace ON users
    USING (workspace_id = NULLIF(current_setting('app.workspace_id', TRUE), '')::uuid)
    WITH CHECK (workspace_id = NULLIF(current_setting('app.workspace_id', TRUE), '')::uuid);
```

Four traps:

- **A PostgreSQL superuser ignores these rules.** The user in `deploy/docker-compose.yml` is one. Make two database users: one that owns the
  tables and runs Flyway, and an ordinary one for the server. Run the tests as the ordinary one, or they prove nothing.
- **The connection must know the workspace.** Set it each time a connection is taken from the pool:
  `SELECT set_config('app.workspace_id', ?, FALSE)`. Always set it, also to empty, so nothing is left from the last request. Setting it
  "for this transaction" is not enough: `AuditService` writes some rows outside any transaction, on purpose, for speed.
- **Jobs have no request, so no workspace.** The key job and the token clean-up must go through the workspaces one by one and set each. A job
  that forgets sees no rows at all and does nothing, silently: let it log how many it handled.
- **It costs one more trip to the database.** Measure `/token` with `tests/k6/token.js` before and after.

### Release 4

```sql
-- V21__plans_and_usage.sql
CREATE TABLE subscriptions (
    workspace_id       UUID PRIMARY KEY REFERENCES workspaces (id),
    plan               VARCHAR(20) NOT NULL DEFAULT 'free',
    status             VARCHAR(20) NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'past_due', 'cancelled')),
    provider           VARCHAR(20),
    provider_ref       VARCHAR(100) UNIQUE,
    current_period_end TIMESTAMPTZ,
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);
-- Each message of the payment provider is handled once, however often it is sent.
CREATE TABLE billing_events (
    provider    VARCHAR(20)  NOT NULL,
    event_id    VARCHAR(200) NOT NULL,
    received_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (provider, event_id)
);
CREATE TABLE usage_daily (
    workspace_id UUID        NOT NULL REFERENCES workspaces (id),
    day          DATE        NOT NULL,
    metric       VARCHAR(30) NOT NULL,   -- logins, tokens, approvals, active_agents
    amount       BIGINT      NOT NULL,
    PRIMARY KEY (workspace_id, day, metric)
);

-- V22__webhooks.sql
CREATE TABLE webhook_endpoints (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id     UUID         NOT NULL REFERENCES workspaces (id),
    url              VARCHAR(500) NOT NULL,
    events           TEXT[]       NOT NULL,
    secret_encrypted BYTEA        NOT NULL,
    enabled          BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE TABLE webhook_deliveries (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id UUID        NOT NULL REFERENCES workspaces (id),
    endpoint_id  UUID        NOT NULL REFERENCES webhook_endpoints (id) ON DELETE CASCADE,
    event_type   VARCHAR(50) NOT NULL,
    body         JSONB       NOT NULL,
    status       VARCHAR(10) NOT NULL DEFAULT 'waiting' CHECK (status IN ('waiting', 'done', 'failed')),
    tries        INT         NOT NULL DEFAULT 0,
    next_try_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_status  INT,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_webhook_deliveries_due ON webhook_deliveries (next_try_at) WHERE status = 'waiting';

-- V23__audit_by_month.sql
-- The old table becomes the first part of a new one that is split by month. Whole months can be dropped later;
-- changing or deleting a single row stays impossible.
ALTER TABLE audit_events RENAME TO audit_events_before;
ALTER TABLE audit_events_before ALTER COLUMN id DROP IDENTITY;
CREATE SEQUENCE audit_events_ids;
SELECT setval('audit_events_ids', (SELECT coalesce(max(id), 0) + 1 FROM audit_events_before), FALSE);

CREATE TABLE audit_events (LIKE audit_events_before INCLUDING DEFAULTS) PARTITION BY RANGE (time);
ALTER TABLE audit_events ALTER COLUMN id SET DEFAULT nextval('audit_events_ids');
ALTER TABLE audit_events ADD CONSTRAINT ux_audit_events UNIQUE (id, time);
CREATE INDEX ix_audit_events_ws_time  ON audit_events (workspace_id, time DESC);
CREATE INDEX ix_audit_events_ws_user  ON audit_events (user_id, time DESC);
CREATE INDEX ix_audit_events_ws_agent ON audit_events (agent_id, time DESC);
CREATE TRIGGER trg_audit_events_append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON audit_events
    FOR EACH STATEMENT EXECUTE FUNCTION audit_events_append_only();

-- Use the first day of the month after the release. A job makes the next months ahead of time.
ALTER TABLE audit_events ATTACH PARTITION audit_events_before FOR VALUES FROM (MINVALUE) TO ('2027-09-01');
CREATE TABLE audit_events_2027_09 PARTITION OF audit_events FOR VALUES FROM ('2027-09-01') TO ('2027-10-01');
-- Each month needs the trigger itself, or a row could be changed by naming the month's table directly.
CREATE TRIGGER trg_audit_events_append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON audit_events_2027_09
    FOR EACH STATEMENT EXECUTE FUNCTION audit_events_append_only();
```

The new `audit_events` also needs its row security again (V20). Try V23 on a copy of real data first: joining the old table reads it once from
start to end, and the log cannot be written meanwhile. If a month has no table, no audit row can be saved, and so **nobody can
log in**. The job must work two months ahead and raise an alarm when the next month is missing.

### Release 5

```sql
-- V24__external_logins.sql
CREATE TABLE workspace_domains (
    domain       VARCHAR(253) PRIMARY KEY,
    workspace_id UUID         NOT NULL REFERENCES workspaces (id),
    proof        VARCHAR(100) NOT NULL,           -- the DNS TXT value the company must publish
    verified_at  TIMESTAMPTZ
);
CREATE TABLE identity_providers (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id     UUID         NOT NULL REFERENCES workspaces (id),
    kind             VARCHAR(10)  NOT NULL CHECK (kind IN ('google', 'github', 'oidc', 'saml')),
    name             VARCHAR(100) NOT NULL,
    settings         JSONB        NOT NULL,
    secret_encrypted BYTEA,
    enabled          BOOLEAN      NOT NULL DEFAULT FALSE,
    UNIQUE (workspace_id, id)
);
CREATE TABLE external_identities (
    provider_id  UUID         NOT NULL,
    subject      VARCHAR(255) NOT NULL,           -- the provider's own id for this person, never the email
    workspace_id UUID         NOT NULL,
    user_id      UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (provider_id, subject),
    FOREIGN KEY (workspace_id, provider_id) REFERENCES identity_providers (workspace_id, id) ON DELETE CASCADE,
    FOREIGN KEY (workspace_id, user_id) REFERENCES users (workspace_id, id)
);
```

### What goes to Redis

As in ADR 0004, only things that live for minutes or hours:

| Key | Holds | Lives |
|---|---|---|
| `pwreset:<sha256 of the token>` | User id and time of the request | 30 minutes |
| `email-verify:<sha256>` | User id and the address | 24 hours |
| `ws-signup:<sha256>` | Email, company name, address | 24 hours |
| `reset:email:<workspace>:<email>`, `reset:ip:<ip>` | Limits for the two email forms | 1 hour |
| `workspace:<host>` | Not here: kept in memory for 60 seconds and announced through `ClusterEvents` | |

## 3.5 Permissions, APIs and actions

**Today** the 8 scopes are in `oauth/ScopeDescriptions` (used by 20 other files) and the APIs in `agentpass.resources`, read by
`config/ResourceServers`.

**Tomorrow** a class `ScopeRegistry` answers the same questions from the database: `supported()`, `describe(scope)`, `find(uri)`,
`mayUseUp(...)`. Keep `openid`, `profile` and `email` fixed in the code.

Do it in this order, so nothing breaks in between: (1) put an interface in front of the two old classes, change all callers, run the
tests; (2) write the database version; (3) at the first start, copy the old settings into the first workspace if it has no API yet;
(4) switch; (5) delete the old classes.

**Action types** turn `ciba/PaymentDetails` into a general rule:

```json
{
  "name": "payment",
  "sentence": "Pay {currency} {amount} to {payee}",
  "fields": [
    {"name": "order_id", "kind": "id",      "label": "Order"},
    {"name": "amount",   "kind": "integer", "label": "Amount", "min": 1, "max": 10000000},
    {"name": "currency", "kind": "choice",  "label": "Currency", "choices": ["LKR"]},
    {"name": "payee",    "kind": "text",    "label": "To", "max": 60}
  ]
}
```

- Only four kinds: `id`, `integer`, `choice`, `text`. No free-form checks written by customers.
- Money stays in whole units; for cents, use the smallest unit and say so in the label.
- **The server writes the sentence**, never the agent. `text` follows the rule in `web/PlainText`.
- Refuse, never clean up. This is how `PaymentDetails` works today, and its tests must pass unchanged for the built-in `payment`.
- An action type in use cannot be changed, only replaced by a new one, so a waiting approval never changes its meaning.

## 3.6 Roles

| Action | Owner | Admin | Developer | Support | Auditor |
|---|---|---|---|---|---|
| See the dashboard | ✅ | ✅ | ✅ | ✅ | ✅ |
| See users | ✅ | ✅ | Search by email only | ✅ | ✅ |
| Disable a user, send a reset link, reset 2-step login | ✅ | ✅ | — | ✅ | — |
| Delete a user | ✅ | ✅ | — | — | — |
| See apps, agents, APIs, action types | ✅ | ✅ | ✅ | ✅ | ✅ |
| Change apps, agents, APIs, action types, webhooks | ✅ | ✅ | ✅ | — | — |
| See the audit log and consents | ✅ | ✅ | ✅ | ✅ | ✅ |
| Export the audit log | ✅ | ✅ | — | — | ✅ |
| Revoke a consent | ✅ | ✅ | — | ✅ | — |
| Invite people, change roles | ✅ | Up to admin | — | — | — |
| Workspace settings, look, sign-up rule | ✅ | ✅ | — | — | — |
| Signing keys, company login, own domain | ✅ | — | — | — | — |
| Billing, close the workspace | ✅ | — | — | — | — |

- Nobody acts on a person whose role is equal or higher, except an owner. So support cannot reset an admin's 2-step login and take
  the account.
- There is always one active owner. `UserRepository.lockActiveAdmins` already solves this for admins, also for two at once: reuse the idea.
- Build it as an annotation on each method, `@Allowed(Permission.AGENTS_WRITE)`, checked in `admin/AdminGuard`. **A method without the
  annotation is refused**, and a test lists all `/admin/api` methods. Forgetting it then shows at once.
- The role is read from the database on every request, as the admin flag is today, never from the session.
- The strong login rule stays for every role.

## 3.7 New API

Errors, CSRF and `X-Correlation-Id` as described in `docs/api-reference.md`. "Same answer" means the answer does not show whether the
account exists.

| Method and path | What it does | Release |
|---|---|---|
| `POST /api/auth/password/forgot` `{email}` | Always 204, same answer. 3 per email and 20 per IP address each hour | 1.1 |
| `POST /api/auth/password/reset` `{token, password}` | 204, or 400 `link_invalid` | 1.1 |
| `POST /api/auth/email/verify` `{token}` | 204, or 400 `link_invalid` | 1.1 |
| `POST /api/account/email/verification` | Sends the email again | 1.1 |
| `POST /api/auth/mfa/recovery` `{code}` | Finishes a 2-step login | 1.1 |
| `POST /api/account/recovery-codes` | 10 new codes, shown once. Needs a login from the last 10 minutes | 1.1 |
| `POST /api/account/password` `{current, next}` | 204, or 400 `wrong_password` | 1.1 |
| `GET`, `POST /admin/api/team/invitations`, `DELETE .../{id}` | Invitations | 2 |
| `PUT /admin/api/team/{userId}/role` | 409 `last_owner` | 2 |
| `GET`, `POST /api/auth/invitation` | Look at one, accept it | 2 |
| `/admin/api/apis`, `/admin/api/apis/{id}/scopes`, `/admin/api/action-types` | List, add, change, delete (409 `in_use`) | 2 |
| `GET`, `PUT /admin/api/settings` | The workspace | 2 |
| `POST /platform/api/signup`, `GET /platform/api/slugs/{slug}` | Create a workspace; is the address free? | 3 |
| `POST /api/auth/welcome` | First login of a new owner | 3 |
| `GET /admin/api/dashboard` | The numbers of C-01, kept 60 seconds | 3 |
| `POST`, `DELETE /api/account/push` | This phone wants messages | 3 |
| `PUT /api/account/profile`, `GET /api/account/export`, `DELETE /api/account` | FR-41. The last two need a fresh login | 3 |
| `GET /admin/api/audit/export?from&to` | CSV, written row by row | 4 |
| `/admin/api/webhooks`, `/admin/api/billing/*` | FR-46, FR-43 | 4 |
| `POST /platform/webhooks/{provider}` | From the payment provider. The signature is checked first | 4 |
| `GET /platform/api/workspaces`, `POST .../{id}/suspend` | FR-45 | 4 |
| `/scim/v2/*` | FR-51 | 5 |
| `GET /logout` (OpenID end session) | FR-53 | 5 |

Every new address must be opened in `config/SecurityConfig`: everything not named there is refused, which is right.

## 3.8 Email and recovery

**Sending.** `MailOutbox.add(template, recipient, values)` writes the row in the caller's transaction. A job runs every 5 seconds: it takes up to
20 due rows with `FOR UPDATE SKIP LOCKED`, sets `next_try_at` 5 minutes ahead and commits, **then** sends, then marks them sent. No
database connection is held while the mail server thinks. After a crash an email may be sent twice, never zero times. Try again after 1, 5, 30
minutes, 2 and 12 hours, then mark it failed.

**What is in the row.** The values hold a working link, so they are encrypted with `keys/SecretBox` (context `email_outbox:<id>`) and emptied after
sending. Never write them to the log.

**No mail server set?** Then `/forgot-password` says "Ask your admin", as today. Do not let the server refuse to start: version 1
installations have none.

**Links** put the token after `#`: `/reset-password#token=...`. Browsers do not send that part, so it reaches no server log. Opening a
link changes nothing; only the button does, because mail scanners open links.

**Rules for a password reset**

1. Make the token with `Secrets.random()`, store only its hash, read and delete it in one step.
2. Refuse a link requested before `password_changed_at`: after one reset the older emails are dead.
3. In one transaction: save the new password, set `sessions_valid_from`, call `RefreshFamilies.revokeAllForUser`, write the audit row, add
   email E-03.
4. **Do not log the person in, and do not turn off 2-step login.** Otherwise the mailbox alone opens the account.
5. **If the email was never verified, also remove all passkeys, the 2-step login and the consents.** Reason: someone could open an account with
   Kasun's address, add their own passkey, and wait. When Kasun later resets "his" password, that passkey would still open the account.
6. The address counts as verified afterwards.
7. A disabled account gets no email, and the answer stays the same.

**Ending old logins.** A session is good only if its login time is after `sessions_valid_from`. Check it in one place,
`AccountStatus.signedIn`. Today `AdminGuard` and some controllers read `SessionUser.of` directly and would miss it, so move them to the
same check.

**Recovery codes.** 10 codes of 16 characters in groups of four, from an alphabet without look-alikes (80 random bits, so a SHA-256
hash is enough). Use one with a single `UPDATE ... SET used_at = now() WHERE ... AND used_at IS NULL`; whoever changes the row wins.
Wrong ones count in the same limit as wrong 6-digit codes. The login counts as strong (`SessionLogin.STRONG`), so an admin can reach the
console and set up a new phone.

**So that emails arrive:** a sending address on its own subdomain, with SPF, DKIM and DMARC records. Locally, Mailpit catches
everything and shows it in the browser.

## 3.9 Billing

```java
/** What AgentPass needs from any payment provider. */
public interface BillingProvider {
    URI checkout(UUID workspaceId, Plan plan, BillingCycle cycle);
    URI customerPortal(String providerRef);
    /** Checks the signature first. Empty: not genuine. */
    Optional<BillingEvent> read(HttpHeaders headers, byte[] body);
}
```

**Which provider** depends on where the client's company is registered. If that is Sri Lanka (checked by web search on 30 December 2026;
**ask each one before signing**):

| Provider | What was found | Good for |
|---|---|---|
| Stripe | I could not confirm that it opens accounts for companies in Sri Lanka. Look at [its list](https://stripe.com/global) | A company registered in a listed country |
| Polar | Names Sri Lanka in its [payout countries](https://polar.sh/docs/merchant-of-record/supported-countries.md). It is the seller of record, so it handles foreign sales tax | Customers abroad |
| Lemon Squeezy | Names Sri Lanka for [bank payouts](https://docs.lemonsqueezy.com/help/getting-started/supported-countries). Also seller of record | Customers abroad |
| Paddle | Sells **to** Sri Lanka. Payouts to a seller there: not confirmed | Ask them |
| PayHere | A Sri Lankan gateway with [recurring payments](https://support.payhere.lk/api-&-mobile-sdk/recurring-api) | Customers in Sri Lanka, in LKR |

**Suggested start:** one seller-of-record provider for everybody. Add PayHere when local customers ask for it.

**Rules**

- The browser coming back from the payment page proves nothing. Only the provider's signed message changes a plan.
- The same message may come twice or late: `billing_events` keeps each one once, and older news never overwrites newer.
- **An unpaid bill never stops end users from logging in.** After 14 days the console becomes read-only except for billing. Suspending is a
  decision made by a person.

**Plans, as a proposal.** The client sets the prices (D-04).

| | Free | Team | Business | Enterprise |
|---|---|---|---|---|
| People active in a month | 1,000 | 10,000 | 50,000 | By contract |
| AI agents | 2 | 20 | 200 | By contract |
| Team members in the console | 2 | 10 | 50 | No limit |
| Audit log kept | 30 days | 90 days | 13 months | 13 months or more |
| Webhooks, own look | — | ✅ | ✅ | ✅ |
| Company login (OpenID Connect, SAML) | — | — | ✅ | ✅ |
| SCIM, own domain | — | — | — | ✅ |

"Kept" is what the console shows. The database keeps every row for 13 months for all plans, because rows can only be removed by whole months
(ADR 0014). Say so in the privacy page.

## 3.10 Security

`docs/threat-model.md` stays the main list. Add these rows, each with a test.

| New danger | Answer |
|---|---|
| Reading another company's data | Three locks (3.3) and the isolation test |
| Using a cookie from one workspace at another | The session names its workspace |
| Cookie planted from a sibling address | Cookie name with the `__Host-` prefix, in the multi mode |
| Taking an account through forgot password | Rules 1 to 7 in 3.8 |
| Using our emails to annoy people | Limits per address and per IP; a stranger's text never appears in an email. The company name is checked with `PlainText` |
| Webhook pointed at our own network | https only; look the name up, refuse private addresses, connect to exactly the address that was checked, follow no redirects, 5 seconds. The same guard for CIMD (FR-54) and for providers' addresses (FR-50) |
| False message from the payment provider | Signature, time limit, each id once |
| A login provider that claims any email | Accounts are matched by the provider's own `subject`. Joining to an existing account needs a login to it first |
| Someone claims a company's domain | A DNS record proves it before company login works for it |
| Support staff misuse their access | Role rules, 1-hour access given by the owner, everything logged |
| Workspaces made by robots | Email first, limits per IP address, reserved words, look-alike names reviewed |
| A leaked master key | Today it cannot be replaced. Add a key number in front of each encrypted value, then re-encrypt in the background. Do this before release 4 |

## 3.11 Privacy

Sri Lanka's data protection act (No. 9 of 2022, changed in 2025) matters here if the client is in Sri Lanka. The newspaper
[Daily FT reports](https://www.ft.lk/front-page/Data-protection-compliance-regime-takes-effect-on-1-Jan-2027/44-795776) that the parts on processing and
on controllers start on **1 January 2027**, before the first line of this plan is built. Customers in Europe bring the GDPR as well. **This is not legal
advice: the client must ask a lawyer (D-06).**

| Data | Why we need it | Kept | Removed by |
|---|---|---|---|
| Email, name | Login, contact | While the account exists | Deleting the account |
| Password hash, passkeys, 2-step secret | Login | While the account exists | The same |
| Consents | Proof of what was allowed | While the account exists | The same |
| Audit rows, with IP address | Security, proof | 13 months | Dropping the month |
| Emails waiting | Sending | Contents until sent, row 30 days | A nightly job |
| Billing contact | Contract | As tax law says | By hand |

- For end users the **customer's company** decides and we only process. The data processing agreement (W-12) says this.
- After an account is deleted, audit rows keep its id but no name or email. Check each detail key in `AuditEventType` for personal data;
  `binding_message` can hold some.

## 3.12 Hosting and delivery

| | Your computer | Staging | Production |
|---|---|---|---|
| What | Docker Compose | One small server with k3s and the Helm chart | Managed Kubernetes with 2 or more nodes and the same chart |
| Database | Container | Container | Managed PostgreSQL 16, copies in two places, restore to any minute |
| Redis | Container | Container | Managed Redis 7 with password, TLS, saved to disk, `noeviction` |
| Address | `*.localhost` | `*.staging.agentpass.example` | `*.agentpass.example` |
| Email | Mailpit | Only to a list of test addresses | Real |
| Updates | — | Automatic from `main` | By hand, by tag |

- **Why Kubernetes?** The chart exists, two copies are proven, and passwords are handled. But it has never been installed on a cluster, so staging
  comes first and is where the surprises should happen.
- **Wildcard certificate:** `*.agentpass.example` needs a DNS check, not the usual HTTP check. Choose a DNS provider that cert-manager
  supports.
- **`*.localhost`** opens your own computer in Chrome without any set-up, and passkeys work there. Other tools may need a hosts entry.
- **Before production:** request limits at the ingress, a NetworkPolicy for port 9091, Alertmanager that reaches your phone, the master
  key in a secret manager, a practised restore. `docs/final-audit/10-deployment-readiness.md` lists the open points.
- **The website** is plain files: any static hosting will do. It stays up when AgentPass is down. The status page must be with another
  company.

**Pipeline.** Keep the CI that exists. Add: build and push images on a tag; install on staging; run `tests/browser` and `tests/e2e` against it; wait
for your click; then production, one copy at a time. Undo with `helm rollback`, which is why migrations only add.

## 3.13 Tests

What exists is strong: 905 server, 196 front end, 333 Python and 24 browser tests. Keep the way of working and add:

| New | What it does |
|---|---|
| **Isolation test** | Reads the list of all endpoints from Spring. For each: a call with Acme's login or token, and Beta's ids and address. Expected: 404 or 401. **A new endpoint that is not in the test fails the build** |
| **Role test** | Every `/admin/api` method with all five roles, against the table in 3.6 |
| **Upgrade test** | Starts the new version on a saved version 1 database, then runs login, refresh, introspect and audit |
| **Email test** | Mailpit in Testcontainers: the email arrives, the link works once, the log has no token |
| **Documentation test** | Runs every code example of the website |
| **Contract test for SDKs** | Both SDKs against a real AgentPass in Docker |
| **Accessibility check** | An automatic scan of each page in the browser tests |
| **Load test** | The k6 scripts on staging, with 100 workspaces instead of one |

## 3.14 SDKs

MediBot already contains the hard parts, tested. Take them out, make them general, and let MediBot use the package.

| Part of the Python SDK | Start from |
|---|---|
| Check a token (ES256 only, `typ`, `iss`, `aud`, key cache with limits) | `medibot/mcp-server/auth.py` |
| Ask `/introspect`, report to `/audit/events` | `medibot/mcp-server/agentpass_api.py` |
| Login with PKCE, discovery | `medibot/agent/oauth.py` |
| Exchange tokens, keep them, renew early | `medibot/agent/tokens.py` |
| Ask for an approval and wait politely | `medibot/agent/ciba.py` |

This is how it should feel. It is a proposal, not existing code:

```python
from agentpass import AgentPass, NotApproved

ap = AgentPass("https://acme.agentpass.example", client_id=..., client_secret=...)

approval = ap.ask(user="kasun@example.com", action="payment",
                  order_id="ord-08e3", amount=1450, currency="LKR", payee="medibot-pharmacy")
try:
    token = approval.wait()          # polls at the right speed, up to 2 minutes
except NotApproved as answer:
    print(answer.reason)             # denied or expired
```

The TypeScript SDK follows with the same names. Both throw an error for anything unexpected; none ever returns "probably fine".
