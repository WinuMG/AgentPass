# ADR 0006: Fixed roles for the console

- Status: Accepted
- Date: 2026-12-30

## Context

In version 1.0 an account was an administrator or nothing (`users.is_admin`). A developer who wants to register one
agent, or a person who only has to read the audit log, needed full power over every account, key and agent.

## Decision

Three fixed roles, stored in `user_roles`; one account can have several:

| Role | May |
|---|---|
| `ADMIN` | Everything |
| `DEVELOPER` | Register agents as their owner, and see only those |
| `AUDITOR` | See everything, change nothing |

What a role allows is a fixed set of named permissions in the code (`lk.agentpass.roles.Role`). Every admin endpoint
names the one permission it needs with `@RequiresPermission`, and `AdminGuard` checks it before the controller runs.

- **An endpoint without the annotation is refused**, also for an administrator. A test holds the whole table of
  endpoints and roles, written by hand, so a new endpoint fails the test until someone decides who may use it.
- **Roles are read from the database at every request.** They are never kept in the session, so a role that is taken
  away stops working at the next request.
- **An agent of somebody else does not exist** for a developer: 404, the same answer as for an unknown id. The owner of
  an agent that a developer registers is always that developer; another owner is refused, not corrected.
- **There is always an administrator.** Removing the last one who can still log in is refused, also when two
  administrators remove each other at the same moment. Nobody changes their own roles.
- The console still needs a passkey or 2-step login, for every role.

## Why

- **Fixed roles, not a role editor.** Three jobs exist today. An editor needs its own checks (who may give what they do
  not have themselves?), and a wrong click there opens the whole system.
- **Permissions, not role names, at the endpoints.** `@RequiresPermission(AGENTS_MANAGE)` says what is needed; which
  role has it is decided in one place.
- **No audit log for developers.** Its rows are about people, not about one agent.

## Consequences

- `users.is_admin` stays for one release and is still written, so version 1.0 can be started again on the same
  database. Nothing reads it. A role given in version 1.1 other than `ADMIN` means nothing to version 1.0.
- The console hides what a person may not do, but that is only for comfort; the server decides.
- One extra read of a small table for every console request. The console has few users, so this costs nothing noticed.
