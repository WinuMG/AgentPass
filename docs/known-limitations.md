# Known limitations

What AgentPass does not do, on purpose or not yet, so nobody finds out by surprise. Security risks and what limits their
harm are in the [threat model](threat-model.md#accepted-risks-and-gaps).

| Limitation | What it means for you | What would change it |
|---|---|---|
| **No email is sent** | No "forgot password", no check that an email address is real (`email_verified` is always false), and sign-up says when an address is already used | An email service and its account |
| **No recovery codes** for 2-step login | Someone who loses their phone needs an admin | One-time recovery codes |
| **The audit log is never cleaned up** | The table grows with use. Nothing can be deleted from it, by design | A retention rule: how long, and where old rows go. The client's decision |
| **A revoked token can live on for minutes** in an API that only checks the signature | At most 5 minutes for agents, 15 for people. AgentPass itself and the MediBot tools refuse it at once | Such an API asks AgentPass before it acts ([ADR 0007](adr/0007-check-every-tool-call.md)) |
| **When AgentPass is down, no MediBot tool works** | Not even searching for a doctor. This is on purpose: a tool never guesses | Two or more copies of AgentPass |
| **A yes cannot be taken back** | A tool that got its "allowed" just before *Suspend* finishes that one action. From the next question on it is refused | The tool would have to be able to undo it |
| **An agent's limit counts whole minutes** | Around the change of a minute an agent can make up to twice its limit. The limit is for the agent, not for each of its users | Another way of counting |
| **A policy knows the tool and the time, not the content** | "No bookings after 18:00" is possible; "no payments over 5,000" is not | More policy types |
| **An approval by policy exists for bookings only** | Payments need one anyway. Another action can be forbidden or limited to hours, not made to ask | A description of that action that a person can read and AgentPass can compare |
| **ID tokens are signed with ES256 only** | An old client library that knows only RS256 cannot check them | A second key type |
| **Permissions (scopes) are fixed in the code** | A new permission needs a new release (`ScopeDescriptions`, `agentpass.resources`) | A page to manage them |
| **Signing keys have no console page** | The rotation is automatic; by hand it is the admin API | A page |
| **Unused self-registered apps stay** until an admin deletes them | They have few rights, but the list grows | A clean-up job |
| **No SAML, no LDAP or Active Directory, no separate tenants** | One AgentPass serves one organisation, and its people have an AgentPass account. Out of scope from the start (project documentation, 1.4) | A project of its own for each |
| **Social login** (FR-18, optional) is not built | People use a password or a passkey | FR-18 |
| **Logout ends the AgentPass session only** | Apps the person logged in to keep their own session | OpenID logout |
| **`id_token_hint`, request objects, `claims`** are not supported | Refused or ignored as the standard says; discovery says so | |
| **An app without PKCE must send a `nonce`** | One of the 35 OpenID conformance modules fails, so AgentPass cannot be certified as it is. **Decided for 1.0:** the safe rule stays | An exception for chosen apps, off by default ([FA-40](final-audit/11-fixes-and-changelog.md#fa-40)) |
| **MediBot is a demo** | Its chats, bookings and orders are in memory and end with a restart; doctors, medicines, patients and payments are made up | A real system behind the tools |
| **The demo agent uses `orjson` 3.13.0, which has four known holes** | **Accepted for 1.0:** it is only in the MediBot agent, which never calls it. On 30 December 2026 no fixed version existed. AgentPass itself does not contain it | A fixed version ([FA-29](final-audit/11-fixes-and-changelog.md#fa-29)) |
| **The first speed target for `/token` is missed** at about 3,000 requests a second on one laptop | **Accepted for 1.0:** a laptop that also runs the load tool and the database is the wrong place to measure. From now on the target is 99 of 100 requests within 100 ms at 500 a second, on the production servers | A measurement on real servers ([FA-31](final-audit/11-fixes-and-changelog.md#fa-31)) |
| **Version 1.0 is delivered with Docker Compose only** | The Helm chart is in the repository and CI checks its files, but it was never tried on a real cluster | A trial on a cluster |
| **The Compose set-up is for one computer** | Plain http, a public database password, no phone passkeys | https in front of it, and own passwords |
