# 05 — The server's code

**Result: VERIFIED PASS**, with two improvements made ([FA-35](11-fixes-and-changelog.md#fa-35),
[FA-07](11-fixes-and-changelog.md#fa-07)) and one weakness left on purpose (packages that know each other, below).

185 Java files, 15,450 lines, 12 packages, one per feature. [Architecture](../architecture.md) says what each package does. Checkstyle and
SpotBugs find nothing.

## Who does what

| Rule | Result | How it was checked |
|---|---|---|
| Controllers handle HTTP, services hold the rules | VERIFIED PASS | All 28 controllers read. Seven look up a row through a repository, and one of them, `/register`, also saves it: a service in between would only pass the call on |
| Answers are their own small records, never a database entity | VERIFIED PASS | No endpoint returns an entity; no secret or hash is in any record |
| A request can only set the fields it is meant to set | VERIFIED PASS | Each request body is a record with exactly those fields |
| Objects get what they need through the constructor | VERIFIED PASS | No field injection. Nothing is kept in static, changeable fields |
| The caller is always the logged-in user or client, never a value in the request | VERIFIED PASS | Every endpoint read; `SecurityChecklistTest`, [07](07-security-audit.md) |
| Times are UTC instants from one injected clock | VERIFIED PASS | Tests move the clock instead of waiting |
| Expired things go away by themselves | VERIFIED PASS | Redis lifetimes, two nightly jobs. Two copies may run them at once |

**Transactions.** A change and its audit row are saved together, or neither is (FA-07). A refusal is recorded in a transaction of its own, so
it stays when the request is undone. Other copies are told about a change only after it is saved. No transaction waits for another server.

**Two requests at once.** Whatever may happen only once is one atomic step: a Lua script or `SET NX` in Redis, or a row lock or unique index in
PostgreSQL. [06](06-database-redis-audit.md#two-requests-at-once) lists them all with their tests.

## Size and shape

| Measure | Value |
|---|---|
| Largest class | `TokenController`, 376 lines |
| Methods over 60 lines | 8 of 884 |
| Longest | `CibaController.authorize` 164, `TokenExchangeHandler.exchange` 137, `AuthorizeRequestValidator.validate` 137 |

The three long ones are numbered checklists: each step either refuses, with its own error and audit row, or goes on to the next. The order is
part of the security, and the whole list can be read in one place next to the standard. They were left as they are.

## Principles and patterns

Used where they solve something:

| Pattern | Where | What it gives |
|---|---|---|
| Strategy, by grant type | `TokenController` hands over to `TokenExchangeHandler`, `CibaTokenHandler`, `RefreshTokenService` | A new grant type does not touch the others |
| Closed sets of results (`sealed interface`) | `ClientAuthentication`, `AccessTokenVerification`, `RefreshResult`, `Registration` | The compiler insists that every case is answered |
| Repository | Spring Data; plain SQL where locks or lists need it | |
| Chain of responsibility | Spring Security's filters, `AuthorizeRequestValidator` | Checks run in a fixed order |
| State, as one script per step | A CIBA request: waiting, approved or denied, used | No step can be skipped or repeated, on any copy |
| Observer | `ClusterEvents`: "app changed", "keys changed" | All copies forget old data at once |
| Adapter | `JpaCredentialRepository` for the WebAuthn library, `OutageAnswers` for database errors | The library's types stay in one class |

**Not used, on purpose:** a factory for tokens (there is one format), a circuit breaker (nothing works without the database, and it must fail
closed anyway), inheritance between services (composition everywhere).

## Weakness left on purpose: packages that know each other

`oauth`, `agents`, `consents`, `ciba`, `delegation`, `admin`, `authn`, `config` and `keys` use each other's classes in circles. They are one
subject, so the code is still easy to follow, but none of them could be taken out alone. `web` knows no other package, and `audit` only `web`.

**Why it stays:** untangling means moving many security classes shortly before the handover, with nothing gained for users. Status: accepted.
**Later:** move the settings into a package of their own, and let `ciba` and `delegation` implement a small `GrantHandler` interface.

## Create, read, change, delete

| | Create | Change | Delete | Rules that are kept |
|---|---|---|---|---|
| Users | Sign-up | Disable, enable, reset 2-step | Yes, with everything they allowed | Never yourself, never the last admin, never the owner of an agent |
| Apps | Admin, or `/register` with few rights | All but id and type; new secret | Yes | Its tokens stop at once |
| Agents | Admin | Suspend, activate, new secret. **Not** the scopes: users agreed to those | Yes, with its consents | End date at most a year away |
| Consents | The user | The user, by allowing again | Never; they are revoked and kept | One open consent per user and agent |
| Passkeys | The user, after a fresh login | Never | The user | Never the last way to log in |
| 2-step login | The user, confirmed by a code | Never | The user with a code, or an admin | |
| Signing keys | Daily job or admin | Next → active → retired | Only once retired | Always exactly one active |
| Audit log | The system | Never | Never | Refused by the database itself |

Lists are paged on the server, at most 100 rows. Ids that do not parse are 400, unknown ones 404, and another person's resource looks exactly
like one that does not exist. Status codes per endpoint: [04](04-api-integration-audit.md).

**Known and accepted:** when two admins edit the same app at the same moment, the later save wins. Both are in the audit log.

## Code that is still alike

Searched with a script that finds six or more equal lines in a row, over all Java, Python and TypeScript files.

| Where | Lines | Why it stays |
|---|---|---|
| The start of `/token`, `/introspect`, `/revoke`, `/bc-authorize`: read the form, check the client | 13 | Three statements that the reader wants to see at each endpoint |
| `api/client.ts` in the two web apps | 26 | The apps are released separately ([03](03-frontend-audit.md)) |
| Table headings and page frames of the console | up to 17 | Markup, not logic |
| Loading the page's data in Account and Consent | 15 | They differ in what they do with a refusal |
| Python | 0 | |

No dead code, no commented-out code, no `TODO` or `FIXME`, no debug output. Values an operator may want to change are settings with safe
defaults; the [deployment guide](../deployment-guide.md) lists them.
