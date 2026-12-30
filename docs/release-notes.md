# Release notes

## 1.1.0 (proposed, not tagged yet)

Until now an administrator could decide what an agent may do only when registering it. Version 1.1 adds control while the
agent is working.

**New**

- **Roles** in the console: administrator, developer (own agents only) and auditor (reads everything).
- **A check before every tool.** The MediBot tools ask AgentPass right before each action. Without a clear yes nothing happens.
- **A real kill switch.** *Suspend* ends every token and waiting approval of an agent for good, also after *Activate*.
- **Policies:** forbid a permission, allow an action only at certain hours, or let a person approve every booking. The approval is
  for exactly that doctor and time.
- **A limit** on the calls of each agent: 60 a minute, or what the administrator chooses.
- **A Security page** with what was refused, and a **Playground** to try a rule without doing anything.

**Updating from 1.0:** read [From 1.0 to 1.1](deployment-guide.md#upgrading-and-going-back) first. In short:

- People log in to each agent once again after the update.
- Remove `INTROSPECT_TOOLS` and `INTROSPECTION_URL` from the tool server.
- When AgentPass is down, no MediBot tool works, not even a search. That is on purpose; run two copies.
- Agents that may pay always need an approval, also those registered without one.
- An agent that makes more than 60 calls a minute needs a higher limit: set it on its page.

## 1.0.0 (proposed, not tagged yet)

The first complete version: a login server for people, apps and AI agents, with the MediBot demo.

**In it**

- Accounts with a password (Argon2id), passkeys and 2-step login; login and sign-up limits.
- OAuth 2.1 and OpenID Connect: code flow with PKCE, refresh token rotation with reuse detection, client credentials,
  revocation, introspection, discovery, self-registration of apps, tokens for one API.
- AI agents with an owner, permissions and an end date; user consent that can be taken back; delegated tokens (RFC 8693);
  human approval of each risky action with a passkey (CIBA) and single-use payment tokens.
- An admin console for users, apps, agents, consents and the audit log.
- An append-only audit log, automatic signing key rotation, metrics, traces, alarms.
- Docker Compose for one computer. The Helm chart for Kubernetes is included but not part of 1.0: it was never tried on a real cluster.

**Changed in the final sprint** (all in the [fix log](final-audit/11-fixes-and-changelog.md)): allowed tool calls are audited
too; a security change is undone when its audit row cannot be saved; Redis password and TLS; `503` instead of an error 500
while the database or Redis is down; the console works on Kubernetes; Spring Boot 4.1.4 closes known holes in its libraries.

**Updating an existing installation**

- The database moves to version 15 by itself at the first start (one new column, `audit_events.correlation_id`). The version
  before still runs on it, so going back needs no restore.
- `AGENTPASS_CONSOLE_URL` now defaults to `http://localhost:5173`. Set it when your console is somewhere else.
- In production the console must be on AgentPass's own address, under `/console`. The Helm chart does this.
- When more than one API may use `/introspect`, set `AGENTPASS_MCP_CLIENT_ID`, so only the tool server can use up a payment token.

**What it does not do:** [known limitations](known-limitations.md).
