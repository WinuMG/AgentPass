# Known limitations

What AgentPass does not do, on purpose or not yet, so nobody finds out by surprise. Security risks and what limits their
harm are in the [threat model](threat-model.md#accepted-risks-and-gaps).

| Limitation | What it means for you | What would change it |
|---|---|---|
| **No email is sent** | No "forgot password", no check that an email address is real (`email_verified` is always false), and sign-up says when an address is already used | An email service and its account |
| **No recovery codes** for 2-step login | Someone who loses their phone needs an admin | One-time recovery codes |
| **The audit log is never cleaned up** | The table grows with use. Nothing can be deleted from it, by design | A retention rule: how long, and where old rows go. The client's decision |
| **A revoked token can live on for minutes** in an API that only checks the signature | At most 5 minutes for agents, 15 for people. AgentPass itself, payments, and tools listed in `INTROSPECT_TOOLS` refuse it at once | List more tools there; each call then asks AgentPass |
| **ID tokens are signed with ES256 only** | An old client library that knows only RS256 cannot check them | A second key type |
| **Permissions (scopes) are fixed in the code** | A new permission needs a new release (`ScopeDescriptions`, `agentpass.resources`) | A page to manage them |
| **Signing keys have no console page** | The rotation is automatic; by hand it is the admin API | A page |
| **Unused self-registered apps stay** until an admin deletes them | They have few rights, but the list grows | A clean-up job |
| **No SAML, no LDAP or Active Directory, no separate tenants** | One AgentPass serves one organisation, and its people have an AgentPass account. Out of scope from the start (project documentation, 1.4) | A project of its own for each |
| **Social login** (FR-18, optional) is not built | People use a password or a passkey | FR-18 |
| **Logout ends the AgentPass session only** | Apps the person logged in to keep their own session | OpenID logout |
| **`id_token_hint`, request objects, `claims`** are not supported | Refused or ignored as the standard says; discovery says so | |
| **An app without PKCE must send a `nonce`** | One of the 35 OpenID conformance modules fails, so AgentPass cannot be certified as it is | A decision to loosen the rule ([FA-40](final-audit/11-fixes-and-changelog.md#fa-40)) |
| **MediBot is a demo** | Its chats, bookings and orders are in memory and end with a restart; doctors, medicines, patients and payments are made up | A real system behind the tools |
| **The Compose set-up is for one computer** | Plain http, a public database password, no phone passkeys | The Helm chart, behind https |
