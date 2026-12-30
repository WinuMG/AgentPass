# Development rules

Read this before you change AgentPass. It is login code: a mistake lets a stranger in. Correct first, clear second, quick third.

## What is where

AgentPass is an identity server for people and AI agents: OAuth 2.1, OpenID Connect, and a person's approval before an agent does
something risky. The [architecture](architecture.md) explains the parts.

| Folder | What it is |
|---|---|
| `server/` | The identity server: Java 21, Spring Boot, PostgreSQL, Redis. Its tests are in `server/src/test` |
| `server/src/main/frontend/` | The user pages (login, account, approvals): React and TypeScript |
| `console/` | The admin console: React and TypeScript |
| `medibot/` | The demo agent and its tool server: Python |
| `tests/` | Tests against the running system: browser, end-to-end, load, security, OpenID conformance |
| `deploy/` | Docker Compose, the Helm chart, monitoring |
| `docs/saas-guide/` | The design and the plan. If the code and the guide disagree, stop and ask |

## Code

- Refuse bad input; never clean it up. If a check cannot be made, the answer is no.
- Every security change writes its audit event in the same transaction (`audit/AuditService`).
- No password, code, secret, token, link or email address in a log.
- New services take the time from the injected `Clock`, not from `Instant.now()`.
- Never hold a database connection during something slow, such as hashing a password. `authn/SignupService` shows how.
- Look in the server's `web` package before you write a helper: limits, secrets, one-time markers and errors are already there.

## Pages

- Every page is React and TypeScript. The server never builds HTML with a template engine such as Thymeleaf.
- A new user page needs its route in two places: `ROUTES` in `web/SpaPages.java` and in `server/src/main/frontend/src/routes.ts`.
- A new server address needs a rule in `config/SecurityConfig.java`. Without one it is refused.
- The content security policy blocks inline and outside scripts and styles. Do not loosen it.

## Database

- Migrations are in `server/src/main/resources/db/migration`. Never edit one that exists: add the next number.
- A migration only adds. Remove a column or table one release later, when no running copy uses it any more.

## Tests

Each change comes with tests that it works, that it refuses what it must refuse, and for the odd cases. Never weaken, skip or delete a
test to make it pass. Integration tests start PostgreSQL and Redis in Docker, so Docker must run.

```bash
cd server && ./mvnw verify                                    # everything, with a new build of the user pages
cd server && ./mvnw verify -Dskip.installnodenpm -Dskip.npm   # the same without the user pages
cd server/src/main/frontend && npm run lint && npm test && npm run build
cd console && npm run lint && npm test && npm run build
cd medibot/mcp-server && uv run ruff check . && uv run pytest
cd medibot/agent && uv run ruff check . && uv run pytest
uv run ruff check scripts tests                               # from the main folder
uv run python tests/security/check_threat_model.py            # from the main folder
```

- Use JDK 21, and check that `JAVA_HOME` points to it.
- Never run a Maven build in a folder where `spring-boot:run` is running: the server uses `server/target/classes`.

## Branches and commits

- One piece of work is one branch from `main`: `feature/...` for something new, `fix/...` for a repair.
- One commit is one idea that builds and passes its tests. Read `git diff --staged` before each commit.
- A message is one plain sentence that says what changed for the user, then two to four short lines on what and why. No prefixes.
- Merge a finished branch with `git merge --no-ff`, after the tests above pass for the parts you changed.
- Never force-push, and never rebase a branch that others use. `main` must stay green on GitHub.
- Never commit a password, a key or an `.env` file.
