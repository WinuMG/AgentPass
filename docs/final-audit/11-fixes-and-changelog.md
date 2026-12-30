# 11 — Issues, fixes and changelog

Every confirmed issue of this audit, once. "Before" is commit `af5efa4`; its line numbers are given so each problem can be
looked up there. Paths under `server/` leave out `src/main/java/lk/agentpass/`.

**Severity.** P0: security broken or data destroyed. P1: a core function broken, or the release blocked. P2: reliability,
security hardening or a clear problem for users. P3: small.

| ID | Severity | Issue | Status |
|---|---|---|---|
| [FA-01](#fa-01) | P1 | Allowed tool calls left no trace in the audit log | FIXED AND VERIFIED |
| [FA-02](#fa-02) | P1 | The product could not be started with Docker | FIXED AND VERIFIED |
| [FA-03](#fa-03) | P1 | On Kubernetes no admin could have used the console | FIXED AND VERIFIED |
| [FA-04](#fa-04) | P1 | Spring Boot and Tomcat versions with known critical holes | FIXED AND VERIFIED |
| [FA-05](#fa-05) | P1 | Handover documents and evidence were missing | FIXED AND VERIFIED |
| [FA-06](#fa-06) | P2 | Sign-up had no limit and left no audit row | FIXED AND VERIFIED |
| [FA-07](#fa-07) | P2 | Security changes stayed even when their audit row could not be saved | FIXED AND VERIFIED |
| [FA-08](#fa-08) | P2 | Two admins could lock everyone out by disabling each other at once | FIXED AND VERIFIED |
| [FA-09](#fa-09) | P2 | Any trusted API could use up another API's payment token | FIXED AND VERIFIED |
| [FA-10](#fa-10) | P2 | MediBot said "nothing was done" when it did not know, and could order twice | FIXED AND VERIFIED |
| [FA-11](#fa-11) | P2 | With the database or Redis down, callers got a bare error 500 | FIXED AND VERIFIED |
| [FA-12](#fa-12) | P2 | Redis could not have a password or encryption | FIXED AND VERIFIED |
| [FA-13](#fa-13) | P2 | PostgreSQL and Redis were open to the whole network | FIXED AND VERIFIED |
| [FA-14](#fa-14) | P2 | Admins were sent to a console address where nothing runs | FIXED AND VERIFIED |
| [FA-15](#fa-15) | P2 | Console pages were wider than a phone or tablet | FIXED AND VERIFIED |
| [FA-16](#fa-16) | P2 | An answer, its log lines and its audit rows could not be matched | FIXED AND VERIFIED |
| [FA-17](#fa-17) | P2 | Nothing raised an alarm | FIXED AND VERIFIED |
| [FA-18](#fa-18) | P2 | CI did not check images, deployment files or secrets | PARTIALLY FIXED |
| [FA-19](#fa-19) | P2 | Container images with system holes that already had a fix | FIXED AND VERIFIED |
| [FA-20](#fa-20) | P2 | Vite version with a critical hole in its development server | FIXED AND VERIFIED |
| [FA-21](#fa-21) | P2 | On Kubernetes the server had only 256 MB for its work | PARTIALLY FIXED |
| [FA-22](#fa-22) | P2 | The chart promised to work with a secret manager and did not | FIXED AND VERIFIED |
| [FA-23](#fa-23) | P3 | Failed tries to turn off 2-step login were not recorded | FIXED AND VERIFIED |
| [FA-24](#fa-24) | P3 | The console could not delete a user | FIXED AND VERIFIED |
| [FA-25](#fa-25) | P3 | All "Remove" buttons had the same name for a screen reader | FIXED AND VERIFIED |
| [FA-26](#fa-26) | P3 | Two pages forgot where the person was going when their login had ended | FIXED AND VERIFIED |
| [FA-27](#fa-27) | P3 | A few browser protection headers were missing | FIXED AND VERIFIED |
| [FA-28](#fa-28) | P3 | Outdated and doubled comments and documents | FIXED AND VERIFIED |
| [FA-29](#fa-29) | P2 | MediBot's `orjson` library has known holes and no fixed version | CONFIRMED ISSUE |
| [FA-30](#fa-30) | P3 | A test of the user pages failed now and then | FIXED AND VERIFIED |
| [FA-31](#fa-31) | P2 | The speed target for the slowest 1% of token requests is missed | CONFIRMED ISSUE |
| [FA-32](#fa-32) | P2 | An agent's leaked secret could not be replaced in the console | FIXED AND VERIFIED |
| [FA-33](#fa-33) | P3 | AgentPass's bare address showed a raw error page | FIXED AND VERIFIED |
| [FA-34](#fa-34) | P3 | On a laptop, buttons of the console's tables were out of view | FIXED AND VERIFIED |
| [FA-35](#fa-35) | P3 | The same code, and two security rules, written in several places | FIXED AND VERIFIED |
| [FA-36](#fa-36) | P3 | The browser's Back button did not work in the console's lists | FIXED AND VERIFIED |
| [FA-37](#fa-37) | P3 | A device added twice at once could be called "failed" instead of "already registered" | FIXED AND VERIFIED |
| [FA-38](#fa-38) | P3 | With Redis full, callers get an error 500 instead of 503 | FIXED AND VERIFIED after the audit |
| [FA-39](#fa-39) | P3 | The phone demo's console could not stay logged in | FIXED AND VERIFIED |
| [FA-40](#fa-40) | P2 | One OpenID conformance module fails, because of a rule made on purpose | CONFIRMED ISSUE |

## P1

### FA-01
**Allowed tool calls left no trace in the audit log.** Audit · FR-15 · FIXED AND VERIFIED

- **Where:** `medibot/mcp-server/server.py:130-245`; `server/oauth/AuditEventsController.java:55`.
- **Before:** the tool server reported only what it refused. Booking, ordering and opening a medical record left a line in its
  own log and nothing in AgentPass.
- **Expected:** "every login, token issue, agent action and approval is written to the audit log" (FR-15).
- **Cause:** `POST /audit/events` accepted one event type, `mcp.access_denied`.
- **Impact:** "the agent did it, not me" could not be answered from the audit log.
- **Fix:** a new event `mcp.access_granted`, saved **before** the tool acts. When it cannot be saved, booking, ordering, paying
  and reading a record do nothing and say so. The server fixes the result and the field list, so a tool server cannot write
  any other history.
- **Changed:** `audit/AuditEventType`, `oauth/AuditEventsController`, tool server `agentpass_api.py`, `server.py`,
  `settings.py`, console `api/audit.ts`.
- **Proof:** `AuditEventsControllerTest` (3 new tests), `medibot/mcp-server/tests/test_allowed_calls.py`, browser journey 16,
  and with PostgreSQL stopped `order_medicine` answered "could not be recorded" and ordered nothing.

### FA-02
**The product could not be started with Docker.** Deployment · Portability, day 59 · FIXED AND VERIFIED

- **Where:** `deploy/docker-compose.yml:32-44`.
- **Before:** only the server had an image. The console, the tool server and MediBot had to be installed and started by hand.
- **Expected:** a stranger clones the repository and starts everything with Docker Compose.
- **Cause:** day 59 of the plan had not been done.
- **Impact:** the client could not start what they receive.
- **Fix:** images for the console, the tool server and MediBot, health checks, `deploy/.env.example`, and
  `deploy/docker-compose.demo.yml` for MediBot. MediBot is a second step because the seed script creates its password.
- **Changed:** `deploy/`, `console/Dockerfile`, `console/nginx/`, `medibot/*/Dockerfile`, `scripts/seed_demo.py`, README.
- **Proof:** the whole stack was built and started this way; all browser journeys ran against it.

### FA-03
**On Kubernetes no admin could have used the console.** Deployment · FR-09 · FIXED AND VERIFIED

- **Where:** `deploy/helm/agentpass/values.yaml:21` (`https://console.agentpass.local`).
- **Before:** the chart put the console on another host name than AgentPass.
- **Expected:** an admin logs in and uses the console.
- **Cause:** the login cookie is only sent to AgentPass's own host. The console on another host never gets it, so every
  request would have been "please log in".
- **Impact:** the console unusable in production, found only after go-live.
- **Fix:** the console is served under `/console` on AgentPass's own address, by the chart, by Compose and by an ingress that
  the chart can now create. The chart refuses a console address on another host.
- **Changed:** `deploy/helm/agentpass/`, `console/vite.config.ts`, `console/src/main.tsx`, `console/nginx/`, CI.
- **Proof:** browser journeys 5 to 8 and 16 to 18 use the console this way; CI checks that the chart refuses another host.

### FA-04
**Spring Boot and Tomcat versions with known critical holes.** Security · RFC 9700, dependencies · FIXED AND VERIFIED

- **Where:** `server/pom.xml:9` (Spring Boot 4.1.2).
- **Before:** CVE-2026-59414 (critical, Spring Boot security), CVE-2026-118028 (critical, Tomcat) and CVE-2026-59273 (medium,
  Spring Security). AgentPass does not use the affected features, so none could be reached; the versions were still wrong to
  ship.
- **Expected:** no known critical or high hole in what is delivered.
- **Cause:** the versions were current when the project started. Nothing checked them afterwards (FA-18).
- **Fix:** Spring Boot 4.1.4, the newest version of the same line, which also brings the fixed Tomcat.
- **Changed:** `server/pom.xml`, one line.
- **Proof:** Trivy found 0 known holes in all 155 Java libraries afterwards; the full test suite passes on the new version.

### FA-05
**Handover documents and evidence were missing.** Documentation · Handover, days 62 to 64 · FIXED AND VERIFIED

- **Before:** no user guide, API reference, deployment guide, database schema, list of limitations or acceptance list; the
  README described week 1.
- **Fix:** all of them written from the real system, and this folder.
- **Changed:** `docs/`, `README.md`, `tests/conformance/final/`, `tests/k6/RESULTS.md`.
- **Proof:** the Compose, demo, backup and test commands were run, and every link inside the repository was checked. The Helm commands were
  only rendered, not run on a cluster.

## P2

### FA-06
**Sign-up had no limit and left no audit row.** Security, audit · FR-01, FR-15 · FIXED AND VERIFIED

- **Where:** `server/authn/SignupController.java:34-47`, `server/authn/SignupService.java:37`.
- **Before:** anyone could create accounts without end. Each try costs a slow password hash, and the answer "already registered"
  could be used to test a long list of email addresses.
- **Fix:** 20 tries per address and hour, counted in Redis before any hashing (`AGENTPASS_SIGNUPS_PER_IP_PER_HOUR`); audit
  events `user.registered` and `user.signup_rate_limited`. The answer itself stays: AgentPass sends no email, so it cannot tell
  the person privately. This is in the [known limitations](../known-limitations.md).
- **Changed:** `authn/SignupController`, `authn/SignupService`, `audit/AuditEventType`, `application.yml`.
- **Proof:** `SignupTest.oneAddressCanOnlyTrySoManySignUpsAnHour`,
  `SignupTest.aNewAccountIsInTheAuditLogWithoutTheEmailOrPassword`.

### FA-07
**Security changes stayed even when their audit row could not be saved.** Audit, data · FR-15 · FIXED AND VERIFIED

- **Where:** `server/keys/KeyRotationService.java:72,92,107,159`; `server/authn/passkey/PasskeyRegistrationController.java:135`;
  `server/authn/totp/TotpSetupController.java:140,162`.
- **Before:** a new signing key, a removed passkey or 2-step login turned off was saved first and recorded afterwards, in two
  separate steps. If the second failed, the change was real and invisible.
- **Expected:** saved together, or not at all.
- **Fix:** one database transaction for the change and its row. Copies are told to reload their keys only after it is saved.
- **Changed:** `keys/KeyRotationService`, `authn/passkey/PasskeyService`, `authn/passkey/PasskeyRegistrationController`,
  `authn/totp/TotpService`, `authn/totp/TotpSetupController`, `authn/SignupService`.
- **Proof:** `ChangesNeedTheirAuditRowTest`: 7 tests in which the database refuses the row "because the disk is full"; each
  change is undone.

### FA-08
**Two admins could lock everyone out by disabling each other at once.** Concurrency · FR-09 · FIXED AND VERIFIED

- **Where:** `server/admin/AdminUserService.java:142`.
- **Before:** "is this the last admin?" was a count followed by a change. Two requests at the same moment both counted two.
- **Impact:** no admin left, and only a database command brings one back.
- **Fix:** the check locks the rows of the active admins, always in the same order, so the second request sees what the first did.
- **Changed:** `admin/AdminUserService`, `authn/UserRepository`.
- **Proof:** `AdminApiTest.twoAdminsRemovingEachOtherAtOnceLeaveOneAdmin`, 10 rounds; it failed on the old code.

### FA-09
**Any trusted API could use up another API's payment token.** Security · FR-13, FR-16 (SEC-09 of the earlier review) · FIXED AND
VERIFIED

- **Where:** `server/oauth/IntrospectionController.java:89`.
- **Before:** `/introspect` uses up a single-use token whichever trusted API asks. A second trusted API could spoil a payment.
- **Fix:** each API can name its own client (`client-id` under `agentpass.resources`, `AGENTPASS_MCP_CLIENT_ID`). Then only that
  client can use the token up; another gets "inactive" and the token stays good. AgentPass warns at startup when several APIs
  are trusted and no owner is set. Compose and the demo set it.
- **Changed:** `config/ResourceServers`, `oauth/TrustedApis`, `oauth/IntrospectionController`, `application.yml`, Helm, Compose.
- **Proof:** `CibaFlowTest.anotherTrustedApiCannotUseUpAPaymentToken`,
  `ResourceServersTest.onlyTheOwnerMayUseUpATokenAndWithoutAnOwnerAnyApiMay`.

### FA-10
**MediBot said "nothing was done" when it did not know, and could order twice.** Reliability · MediBot · FIXED AND VERIFIED

- **Where:** `medibot/agent/tools.py:109-123`; `medibot/mcp-server/server.py:173`.
- **Before:** after a time-out MediBot told the person nothing had happened, although the order may have gone through. Asking again
  then made a second order.
- **Fix:** "nothing was done" only when no connection was ever made; otherwise "it is not known". Each order carries an
  `Idempotency-Key` that MediBot's code makes, never the AI: the same order again gives the first order back.
- **Changed:** agent `tools.py`, `web.py`; tool server `gate.py`, `data.py`, `server.py`.
- **Proof:** 10 new tests in the agent, 8 in the tool server, and `tests/e2e/test_parallel_requests.py` (one order for one key).

### FA-11
**With the database or Redis down, callers got a bare error 500.** Reliability · FIXED AND VERIFIED

- **Where:** nothing handled it; the session is read from Redis before any controller runs.
- **Before:** `500 Internal Server Error`, once as Tomcat's own HTML page. An app cannot tell "try again" from "broken".
- **Expected:** a clear answer, and nothing allowed.
- **Fix:** `503 temporarily_unavailable` with `Retry-After`, in a form both apps and our pages understand; a person at `/authorize`
  sees a page that says so. One log line without a stack trace.
- **Changed:** new `web/OutageAnswers`, `OAuthErrorPage.tsx`.
- **Proof:** `OutageAnswersTest` (7), and PostgreSQL, Redis and one copy stopped for real ([09](09-testing-results.md)).

### FA-12
**Redis could not have a password or encryption.** Security · FIXED AND VERIFIED

- **Where:** `server/src/main/resources/application.yml:27`.
- **Before:** only host and port could be set. Redis holds login sessions, so whoever reaches it can become anyone.
- **Fix:** `REDIS_USERNAME`, `REDIS_PASSWORD`, `REDIS_SSL`, also in the chart.
- **Changed:** `application.yml`, Helm chart.
- **Proof:** run against a Redis with a password and TLS. With a wrong password or an unknown certificate the server does not start.

### FA-13
**PostgreSQL and Redis were open to the whole network.** Security · FIXED AND VERIFIED

- **Where:** `deploy/docker-compose.yml:15,25`.
- **Before:** both listened on every address of the computer, with a password that is in a public file.
- **Fix:** both, and AgentPass itself, listen on this computer only (`127.0.0.1`).
- **Proof:** `docker ps` shows only `127.0.0.1` addresses.

### FA-14
**Admins were sent to a console address where nothing runs.** Configuration · FR-09 · FIXED AND VERIFIED

- **Where:** `server/config/ConsoleSettings.java:17`, `application.yml:115`.
- **Before:** after logging in, the browser went to port 5174. The console runs on 5173.
- **Fix:** the right default.
- **Proof:** `LoginTest`, `TotpFlowTest`, browser journey 5.

### FA-15
**Console pages were wider than a phone or tablet.** User interface · FR-09 · FIXED AND VERIFIED

- **Where:** `console/src/index.css:61,110`.
- **Before:** a wide table pushed the whole page out of the screen, and hidden labels for screen readers made it wider still.
- **Fix:** two lines of CSS: the table scrolls inside its own box.
- **Proof:** browser journey 17 opens every page at 375, 768 and 1280 pixels and fails if one is wider than the screen.

### FA-16
**An answer, its log lines and its audit rows could not be matched.** Observability · FR-15 · FIXED AND VERIFIED

- **Before:** no common number, so "what happened in this request?" meant comparing times.
- **Fix:** every answer has an `X-Correlation-Id`. The same number is in each log line of the request and in its audit rows (new
  column, migration `V15`), and the console shows it. AgentPass makes the number itself and ignores one that is sent to it.
- **Changed:** new `web/CorrelationId`, `audit/AuditService`, `audit/AuditQueries`, `V15__audit_correlation_id.sql`, console
  `Audit.tsx`.
- **Proof:** `CorrelationIdTest` (4), browser journey 16.

### FA-17
**Nothing raised an alarm.** Observability · FIXED AND VERIFIED

- **Where:** `deploy/prometheus/prometheus.yml` had no rules.
- **Fix:** five rules: server down, more than 1% errors, slow tokens, requests waiting for the database, many failed logins.
- **Changed:** `deploy/prometheus/alerts.yml`, `prometheus.yml`, `docker-compose.yml`.
- **Proof:** `promtool check rules`. Sending the alarm to a phone needs an Alertmanager, which is the operator's choice.

### FA-18
**CI did not check images, deployment files or secrets.** Supply chain · Code quality · PARTIALLY FIXED

- **Where:** `.github/workflows/ci.yml`.
- **Before:** the tests ran, but no image was built, no library was checked for known holes, and steps were pinned to names that
  their owners can point at other code.
- **Fix:** every step pinned to an exact commit; new jobs build the four images, refuse known High and Critical holes that have a
  fix, list what is inside (SBOM), check Compose, Helm and the alert rules, and search the whole history for secrets.
- **Proof:** every command was run on this computer and passed; `actionlint` finds nothing.
- **Open:** the jobs have not run on GitHub yet, because nothing was pushed.

### FA-19
**Container images with system holes that already had a fix.** Supply chain · FIXED AND VERIFIED

- **Where:** `server/Dockerfile:12`, and the new images.
- **Before:** 6 High or Critical holes with a fix in the server image, 39 in the console image as first built.
- **Cause:** public base images are rebuilt only now and then.
- **Fix:** each build installs the current system updates; the console uses the small nginx image with the current nginx.
- **Proof:** Trivy: 0 in all four images. Holes without any fix remain in the two Python images' system packages (Debian has
  none yet); CI will refuse them on the day a fix appears.

### FA-20
**Vite version with a critical hole in its development server.** Supply chain · FIXED AND VERIFIED

- **Where:** `console/package.json:30`, `server/src/main/frontend/package.json:31` (8.3.5).
- **Before:** [GHSA-p4f5-76q4-ffq7](https://github.com/advisories/GHSA-p4f5-76q4-ffq7): remote code execution when the
  development server is open to the network. It is a tool for developers and never part of the product.
- **Fix:** Vite 8.3.8 in both.
- **Proof:** `npm audit`: 0 in both.

### FA-21
**On Kubernetes the server had only 256 MB for its work.** Performance · Reliability · PARTIALLY FIXED

- **Where:** `deploy/helm/agentpass/values.yaml:48-53`.
- **Cause:** Java takes a quarter of the container's memory unless told otherwise. Every password check needs 16 MB of its own.
- **Fix:** `javaOptions: -XX:MaxRAMPercentage=60` in the chart, which can be changed.
- **Proof:** `helm template` shows the setting in the container. **Open:** not tried on a real cluster ([10](10-deployment-readiness.md)).

### FA-22
**The chart promised to work with a secret manager and did not.** Deployment · FIXED AND VERIFIED

- **Where:** `deploy/helm/agentpass/values.yaml:36`.
- **Before:** a comment said "or use an external secret manager", but the chart always made its own Secret and insisted on the
  passwords.
- **Fix:** `secrets.existingSecret` names a Secret made elsewhere.
- **Proof:** `helm template` with and without it; the chart still refuses to install without passwords.

### FA-29
**MediBot's `orjson` library has known holes and no fixed version.** Supply chain · MediBot · CONFIRMED ISSUE, accepted for now

- **Where:** `medibot/agent/uv.lock`, brought in by LangGraph.
- **What:** four advisories (CVE-2026-111182, -111186, -111189, -120506); one is rated critical. 3.13.0 is the newest version.
- **Why it is accepted:** MediBot never calls it (0 calls while its 133 tests ran), it is the demo and not AgentPass, and nothing
  can be installed instead. AgentPass's own server does not contain it.
- **To do:** update as soon as a fixed version exists. **Needs the owner's approval.**

### FA-32
**An agent's leaked secret could not be replaced in the console.** Missing function · FR-09, FR-10 · FIXED AND VERIFIED

- **Where:** `console/src/api/agents.ts:72` (`rotateAgentSecret`, called by no page), `console/src/pages/Agents.tsx`.
- **Before:** the server could give an agent a new secret, and the page that shows a new agent's secret says "make a new one with
  *Rotate secret*". There was no such button for agents.
- **Impact:** after a leak, the admin had to delete the agent, and with it every permission users had given it.
- **Fix:** the button, with the same question and the same "shown once" box as for apps.
- **Changed:** `console/src/pages/Agents.tsx`, `Agents.test.tsx`.
- **Proof:** 2 new console tests; journey 22 rotates the secret of a working agent: the old one is refused, the new one works.

## P3

### FA-23
**Failed tries to turn off 2-step login were not recorded.** Audit · FR-08, FR-15 · FIXED AND VERIFIED

- **Where:** `server/authn/totp/TotpSetupController.java:154-160`.
- **Impact:** someone at an unlocked computer could guess codes without leaving a trace.
- **Fix:** each failed or blocked try is an audit row with its reason.
- **Proof:** `TotpFlowTest.failedAttemptsToTurnItOffAreInTheAuditLog`.

### FA-24
**The console could not delete a user.** Missing function · FR-09 · FIXED AND VERIFIED

- **Where:** `console/src/pages/Users.tsx:252`. The server could do it; no button called it.
- **Fix:** a *Delete* button. The admin types the email address to confirm, and the reason is shown when the server refuses.
- **Proof:** 2 new console tests, browser journey 18.

### FA-25
**All "Remove" buttons had the same name for a screen reader.** Accessibility · FR-07 · FIXED AND VERIFIED

- **Where:** `server/src/main/frontend/src/pages/AccountPage.tsx:179`. **Fix:** the name says which passkey ("Remove Laptop").
- **Proof:** `AccountPasskeys.test.tsx`.

### FA-26
**Two pages forgot where the person was going when their login had ended.** User interface · FR-08, FR-11 · FIXED AND VERIFIED

- **Where:** `ConnectedAgentsPage.tsx:40`, `TotpSetupPage.tsx:34,80`.
- **Before:** after logging in again the person was on the account page and had to find the way back.
- **Fix:** one shared `loginThen(page)` in `routes.ts`, now used by all four pages that need it.
- **Proof:** `ConnectedAgentsPage.test.tsx`, `TotpSetupPage.test.tsx`.

### FA-27
**A few browser protection headers were missing.** Security · FIXED AND VERIFIED

- **Where:** `server/config/SecurityConfig.java:100`; the new console image.
- **Fix:** `Cross-Origin-Resource-Policy` on the server; the console sends the same set of headers as the server.
- **Proof:** `SecurityChecklistTest`, OWASP ZAP.

### FA-28
**Outdated and doubled comments and documents.** Documentation · FIXED AND VERIFIED

- **Where:** `docs/architecture.md`, `README.md`, `medibot/mcp-server/README.md` (named a limit that no longer existed),
  `server/admin/AdminClientService.java:136-148`.
- **Fix:** rewritten to match the code.

### FA-33
**AgentPass's bare address showed a raw error page.** User interface · FR-01 · FIXED AND VERIFIED

- **Where:** `server/config/SecurityConfig.java:59`; no page for `/` or for wrong addresses.
- **Before:** typing AgentPass's address without a path gave "Whitelabel Error Page … type=Forbidden", and so did every mistyped
  address. Asking for `/error` itself counted as a server error, so anyone could set off the alarm.
- **Fix:** `/` leads to the account page, or to the login. A wrong address shows a page in AgentPass's own design. The status codes stay
  as they were, and programs still get JSON. `/error` cannot be asked for.
- **Changed:** new `web/ErrorPage`, `web/WebConfig`, `config/SecurityConfig`, new `NotFoundPage.tsx`, `App.tsx`.
- **Proof:** `ErrorPageTest` (4 tests, 3 failed before), `NotFoundPage.test.tsx`, journeys 1 and 17.

### FA-34
**On a laptop, buttons of the console's tables were out of view.** User interface · FR-09 · FIXED AND VERIFIED

- **Where:** `console/src/index.css:117` (`.row-actions`), `console/src/pages/Apps.tsx`, `Agents.tsx`.
- **Before:** at 1280 pixels *Suspend*, *Edit* and *Delete* on Agents and Apps, and part of *Revoke* on Consents, appeared only after
  scrolling the table sideways.
- **Fix:** a row's buttons stay at the right edge while the table scrolls under them, and long lists of scopes wrap. On Agents the status
  now comes right after the name, and the client id last.
- **Proof:** journey 17 fails when a button is out of view on a desktop. It checks every table of the console.

### FA-35
**The same code, and two security rules, written in several places.** Code quality · FIXED AND VERIFIED

- **Where (server):** which addresses may be registered was written three times (`admin/ClientRules.java:91`, `agents/AgentRules.java:153`,
  `config/ResourceServers.java:85`), what a refusal may write to the audit log twice (`ciba/CibaController.java:281`,
  `delegation/TokenExchangeHandler.java:243`), making a random secret seven times, SHA-256 five times, splitting a list of scopes six times.
- **Where (pages):** loading a list, paging, the search field and the error side of a form were copied between console pages, and the
  2-step code field between three user pages.
- **Impact:** a rule made stricter in one place would have stayed as it was in the others.
- **Fix:** one place each: `web/ExactUrls`, `web/Secrets`, `delegation/Attempt`, `ScopeDescriptions.split`; `useLatest`, `useListParams`,
  `useFieldErrors`, `Pager`, `EmailSearch`; `CodeField`. No answer changed.
- **Proof:** new `ExactUrlsTest`, `SecretsTest`, `AttemptTest`; the whole test suite. What is still alike is listed in
  [05](05-backend-architecture-audit.md#code-that-is-still-alike).

### FA-36
**The browser's Back button did not work in the console's lists.** User interface · FR-09 · FIXED AND VERIFIED

- **Where:** `console/src/pages/Users.tsx:53-81`, `Consents.tsx:32-60`, `Audit.tsx:85-101`.
- **Before:** on Users, going back to an earlier search jumped forward again after a moment, because the search field kept its newer text. On
  Consents and the audit log, going back from page 2 left the list.
- **Fix:** the field follows the address, and each page of a list is a step that Back undoes.
- **Proof:** one new test each in `Users.test.tsx` and `Consents.test.tsx`; both failed before.

### FA-37
**A device added twice at once could be called "failed" instead of "already registered".** Concurrency · FR-07 · FIXED AND VERIFIED

- **Where:** `server/authn/passkey/PasskeyService.java:181`.
- **Before:** AgentPass asks "is this device known?", and so does the WebAuthn library a moment later. When another request added the
  device in between, the person got a general "failed". The device was never added twice.
- **How it was found:** a test that adds one device from two requests at once failed in one run out of many.
- **Fix:** the same answer, whichever check finds the device.
- **Proof:** `PasskeyFlowTest.aDeviceAddedByAnotherRequestDuringTheChecksIsAlreadyRegistered` makes the moment repeatable; it failed before.

### FA-38
**With Redis full, callers get an error 500 instead of 503.** Reliability · FIXED AND VERIFIED after the audit, on 30 December 2026

- **Where:** `server/web/OutageAnswers.java` knew "Redis cannot be reached" but not "Redis has no memory left".
- **Seen:** with Redis limited to 1 MB, login and `/introspect` answered `500`. Nothing was allowed, no internal detail was shown, and logins
  worked again as soon as Redis had memory.
- **Impact:** a caller is not told to try again later.
- **Fix:** Redis's own "OOM command not allowed" is treated as an outage: `503` with `Retry-After`. Every other refusal of Redis is still a
  `500`, because it means a mistake in AgentPass.
- **Proof:** `FullRedisTest` with a real Redis limited to 1 MB: login and `/introspect` answer `503`, and login works again once there is
  memory. `OutageAnswersTest` checks that other Redis errors stay a `500`.

### FA-39
**The phone demo's console could not stay logged in.** Documentation · FIXED AND VERIFIED

- **Where:** `docs/demo/README.md`, step 6.
- **Before:** the console on `localhost` was told to log in at the tunnel's address. The login cookie belongs to one host name, so the
  console would never have received it.
- **Fix:** the console uses `http://localhost:8080`, also when AgentPass's public address is a tunnel.
- **Proof:** the conformance run does this: AgentPass's public address is another https host, and an admin logs in and works through
  `localhost`. Found by reading; the phone itself was not tried.

### FA-40
**One OpenID conformance module fails, because of a rule made on purpose.** Standards · FR-02 · P2 · CONFIRMED ISSUE, needs a decision

- **Where:** `server/oauth/AuthorizeRequestValidator.java`: an app without PKCE must send a `nonce`.
- **Seen:** `oidcc-ensure-request-without-nonce-succeeds-for-code-flow` expects a login with neither to work.
- **Two rules disagree:** OpenID Connect Core makes the `nonce` optional in the code flow; OAuth 2.1 (7.5.1) wants PKCE or a `nonce`, so a
  stolen code cannot be used.
- **To do:** the owner chooses. Keep it: safer, no certification. Or allow it for chosen confidential apps: certification becomes possible.

### FA-30
**A test of the user pages failed now and then.** Tests · FIXED AND VERIFIED

- **Where:** `server/src/main/frontend/src/routes.test.tsx`. Its stand-in for the server answered the passkey list with the wrong shape.
- **Fix:** the stand-in answers with a list, as the server does. **Proof:** all 117 tests pass.

### FA-31
**The speed target for the slowest 1% of token requests is missed.** Performance · P2 · CONFIRMED ISSUE, open

- **Target:** 99 of 100 requests under 20 ms at 3,000 a second. **Measured:** see [08](08-performance-audit.md).
- **Cause as far as known:** every token waits until its audit row is safely in the database. The owner decided earlier to keep it that way.
- **To do:** measure on a real server, where the load tool, the database and AgentPass do not share one laptop.
