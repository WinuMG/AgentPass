# 5. Work packages

One package is one branch and one pull request. Each has a prompt to paste into your AI tool. The prompts are short because the general
rules are in [`docs/development-rules.md`](../development-rules.md), which WP-00 creates. Every piece of work starts by reading that file.

**When?** Each package is split into tasks with days and hours in [4.5](04-release-plan.md#45-week-by-week-task-by-task).

**Sizes:** S = 1 work day, M = 2 to 3, L = 4 to 6, where a work day is a little under 7 hours. The plan calculates with 6, 16 and 32 hours. Packages up to
WP-08 are smaller and have only hours, in the plan.

---

## Release 1.0: close version 1

<a id="wp-00"></a>
### WP-00 Development rules

- **Why:** without written rules you repeat them in every prompt, and forget one.
- **Files:** new `docs/development-rules.md`.
- **Done when:** someone new answers "What are the rules here?" from that file alone.

```text
Create docs/development-rules.md, at most 80 lines, in simple English. Read README.md, docs/architecture.md and
docs/saas-guide/README.md first. It must say:
- What the project is, and where the server, user pages, console, MediBot and tests are.
- One branch for each piece of work, one idea in each commit, plain messages, merge with --no-ff. Never force-push.
- All pages are React + TypeScript. Never Thymeleaf.
- Use JDK 21. Never run a Maven build while my server runs: it uses server/target/classes.
- Never edit a database migration that exists. Migrations only add; removing comes one release later.
- Refuse bad input, never clean it up. If a check cannot be made, the answer is no.
- Every security change writes an audit event in the same transaction. No secret, token or email in the logs.
- A new page needs web/SpaPages.ROUTES and routes.ts. A new address needs config/SecurityConfig.
- Each change comes with tests: it works, it refuses, and the odd cases.
- The design is in docs/saas-guide. If the code and the guide disagree, stop and ask me.
- The commands to test each part, from the README.
Check every command and path before you write it down.
```

<a id="wp-01"></a>
### WP-01 Green CI and open decisions

- **Covers:** NFR-09 and the open points of `docs/final-audit/12-final-handover-report.md`.
- **Why:** "it works on my computer" is not proof for a client.

**Steps**

1. Open *Actions* on GitHub. `main` is pushed, so the jobs should have run. Fix what is red.
2. Decide, and write the answer into `docs/known-limitations.md`:
   - **FA-29** (`orjson` in MediBot): look for a version after 3.13.0. If there is none, accept it: it is only in the demo.
   - **FA-31** (speed): accept, and use NFR-02 from now on. A laptop is the wrong place to measure.
   - **FA-40** (certification): keep the safe rule for now. See D-01.
3. Kubernetes: deliver 1.0 **with Docker Compose only**, and say so. The chart is tried in WP-20.

- **Done when:** all CI jobs are green and the three answers are written down.

```text
CI on GitHub shows these failures: <paste the log>. Find the cause of each one and fix the cause, not the check. Do not
weaken or skip a job. If a job can only fail on GitHub's computers, explain why before you change it.
Afterwards tell me which command proves each fix on my computer.
```

<a id="wp-02"></a>
### WP-02 Rehearsal, video, tag (by hand)

1. Follow `docs/demo/README.md` with a real phone. Three runs in under 3 minutes each. Write problems into `docs/demo/issues.md`.
2. No video yet: it is recorded in week 13, when it can show the finished product.
3. Clone the repository on another computer and follow the quick start, reading only what is written.
4. Finish the open rows in `docs/acceptance.md`. Tag `v1.0.0`.

- **Done when:** someone else can start AgentPass from the README without asking you.

---

## Release 1.1: recovery

<a id="wp-03"></a>
### WP-03 A full Redis answers 503

- **Covers:** FA-38. **Files:** `server/src/main/java/lk/agentpass/web/OutageAnswers.java`, `OutageAnswersTest.java`.
- **Done when:** with Redis limited to 1 MB, login and `/introspect` answer 503 with `Retry-After`.

```text
Fix FA-38 (docs/final-audit/11-fixes-and-changelog.md). With Redis out of memory, callers get 500; they must get the same 503 as
in any outage. Extend web/OutageAnswers: recognise Redis's "OOM command not allowed" error by its cause, and nothing broader, so that
real bugs still show as 500. First write a failing test with a Redis container limited to 1 MB, then fix it. Update the fix log,
known-limitations and the outage table in the deployment guide.
```

<a id="wp-04"></a>
### WP-04 Email sending

- **Covers:** FR-19. **Read:** [3.8](03-technical-design.md#38-email-and-recovery), the first migration in 3.4.
- **Files:** new package `mail` (`MailOutbox`, `MailJob`, `MailTemplates`), migration `V16`, `server/pom.xml` (`spring-boot-starter-mail`),
  `application.yml`, `deploy/docker-compose.yml` (Mailpit), Helm values, deployment guide.
- **Tests:** sent once; mail server down, then up; two servers running the job at once; rollback leaves no email; no link in the log; the
  values are gone after sending.
- **Done when:** the FR-19 check passes.

```text
Build email sending (FR-19) exactly as docs/saas-guide/03-technical-design.md 3.8 "Sending" describes, with migration V16 from
section 3.4 (all of it: WP-05 to WP-08 need the rest). New package lk.agentpass.mail. Reuse keys/SecretBox. The job claims rows with
FOR UPDATE SKIP LOCKED, commits, and only then talks to the mail server. Without a mail server configured, AgentPass must start
and work as before; offer MailOutbox.isEnabled() for the pages. Emails have a text and an HTML version; every value is escaped in the HTML.
Add Mailpit to docker compose on 127.0.0.1 only. Test with Testcontainers and Mailpit.
Make a plan first and show me the list of classes.
```

<a id="wp-05"></a>
### WP-05 Forgot password

- **Covers:** FR-20. **Read:** "Rules for a password reset" and "Ending old logins" in [3.8](03-technical-design.md#38-email-and-recovery);
  pages U-01, U-04, U-05.
- **Files:** `authn/PasswordResetService`, `PasswordResetController` (new), `authn/AccountStatus`, `authn/SessionUser` and its callers, `admin/AdminGuard`,
  `audit/AuditEventType`, `web/SpaPages`, `config/SecurityConfig`, two React pages.
- **Tests:** one for each of the 7 rules, plus: link used twice, by two requests at once, after 30 minutes, older link after a reset; unknown and
  known email answer alike and equally fast; limits; an open session in another browser ends, also at `/admin/api`.
- **Done when:** the FR-20 check passes and `docs/threat-model.md` has the new rows.

```text
Build "forgot password" (FR-20). Follow docs/saas-guide/03-technical-design.md section 3.8, all 7 rules, and pages U-04 and U-05 in
02-web-pages.md. Give me a table: rule -> class -> test, before you write code.
Important: a session is valid only if its login time is after users.sessions_valid_from. Put this check in one place
(authn/AccountStatus) and move every caller of SessionUser.of that decides about access to it, including admin/AdminGuard. List the callers
you found. Put the token behind # in the link. New audit events: password.reset_requested, password.reset. An unknown address is
never written to the log. The answer time for known and unknown emails must not differ noticeably.
```

<a id="wp-06"></a>
### WP-06 Verify the email address

- **Covers:** FR-21. **Files:** `authn/EmailVerificationService` (new), `SignupService`, `User`, `AccountPage.tsx`, page U-06.
- **Rules:** verification is a reminder, not a lock: existing accounts keep working. The link names the address, so a link for an old
  address does nothing.
- **Tests:** `/userinfo` and the ID token say `email_verified: true` afterwards; opening the link without pressing the button changes nothing.
- **Done when:** the FR-21 check passes.

```text
Build email verification (FR-21) with the mail package from WP-04 and page U-06. Send email E-02 after sign-up, in the same transaction.
An unverified account shows a notice on the account page with "Send again" (limited to 3 an hour) and is not blocked. The link holds a
random token whose hash is in Redis with the user id and the address; it works only while the account still has that address.
Confirming is a POST after a click, never the GET. New audit event email.verified. Update known-limitations.md.
```

<a id="wp-07"></a>
### WP-07 Recovery codes

- **Covers:** FR-22. **Read:** "Recovery codes" in [3.8](03-technical-design.md#38-email-and-recovery); pages U-03, U-08.
- **Files:** `authn/totp/RecoveryCodes` (new), `MfaController`, `TotpService`, `SessionLogin`, `TotpSetupPage.tsx`, `MfaPage.tsx`.
- **Tests:** each code once, also with two requests at once; new codes cancel old ones; turning 2-step login off deletes them; wrong codes hit the
  same limit; an admin with a recovery code reaches the console.
- **Done when:** the FR-22 check passes.

```text
Build recovery codes (FR-22) as in docs/saas-guide/03-technical-design.md 3.8. 10 codes, 80 random bits each, shown once after 2-step
login is confirmed, stored as SHA-256. Using one is a single UPDATE that only one request can win. Wrong ones count in the existing
2-step limit. Accept lower case and missing dashes. Login method "password+recovery" counts as strong. People who already have
2-step login see a notice asking them to create codes. Audit events: recovery_codes.created, recovery_code.used. Never log a code.
```

<a id="wp-08"></a>
### WP-08 Change password and security notices

- **Covers:** FR-23, FR-24. **Files:** `authn/PasswordChangeController` (new), page U-09, `mail/MailTemplates`.
- **Tests:** a wrong current password counts as a failed login; this browser stays logged in, others end; a passkey-only account can set a
  first password after a fresh login; each notice is sent once.
- **Done when:** the FR-23 and FR-24 checks pass. Then update the user guide, limitations and release notes.

```text
Build "change password" (FR-23, page U-09) and the security notices (FR-24, emails E-03 to E-06). Changing the password sets
sessions_valid_from, renews this browser's session so it stays logged in, and ends all refresh token families of the user through
oauth/RefreshFamilies. Notices are added to the outbox in the same transaction as the change they tell about.
The browser name in the email comes from a short fixed list, never the raw User-Agent text.
```

---

## Release 2: workspaces

<a id="wp-10"></a>
### WP-10 The workspace and its context

- **Covers:** FR-25 (part 1), FR-31. **Size:** M. **Read:** all of [3.3](03-technical-design.md#33-workspaces).
- **Files:** new package `workspaces` (`Workspace`, `WorkspaceContext`, `WorkspaceFilter`, `WorkspaceDirectory`), migration for workspaces,
  `config/AgentPassProperties`.
- **Tests:** single mode behaves exactly as before (all existing tests pass unchanged); unknown host 404; suspended 403; the context is empty
  after every request, also after an error.
- **Done when:** the V17 migration has run on a copy of a version 1 database and everything still works.

```text
Start workspaces (FR-25, FR-31), step 1 of 4: only the table, the context and the filter. Read docs/saas-guide/03-technical-design.md 3.3
and 3.4 completely. Use migration V17 from there. Two modes: single (default, no behaviour change at all) and multi. The filter runs after
web/OutageAnswers and before the session filter. Never build an address from the Host header: look it up. Existing tests must pass
without being edited; tell me if one has to change and why. Do not touch users, keys or sessions yet.
```

<a id="wp-11"></a>
### WP-11 Users, apps and sessions belong to a workspace

- **Covers:** FR-25 (part 2). **Size:** L. **Read:** the table "What has to change in the code" in 3.3.
- **Files:** all entities, `UserRepository`, `ClientRepository`, `ClientCache`, the five classes with plain SQL, `SessionLogin`, `AccountStatus`,
  `LoginRateLimiter`, `AuthorizationCodeStore`, `CibaRequests`, `RefreshTokenService`, `RegistrationController`.
- **Also:** in the mode `multi` the session cookie gets the `__Host-` prefix (3.10).
- **Tests:** same email in two workspaces; Acme's cookie at Beta is refused; Acme's login code, refresh token, approval ticket and app secret
  fail at Beta; failed logins at Acme do not block Beta.
- **Done when:** the isolation test (3.13) covers every endpoint and passes.

```text
Workspaces, step 2 of 4: data and sessions. Follow the table "What has to change in the code" in docs/saas-guide/03-technical-design.md 3.3.
FIRST write the isolation test from 3.13: it reads all endpoints from Spring's RequestMappingHandlerMapping, and an endpoint without a case
fails the build. Watch it fail, then make it pass. Use Hibernate @TenantId, but prove with a test that findById, delete and lock queries
respect it; if one does not, add the workspace by hand. Add it by hand in the five classes that use JdbcTemplate.
Store the workspace in the session and refuse it elsewhere. Go class by class and give me the list with what you changed.
```

<a id="wp-12"></a>
### WP-12 Own keys, issuer and passkeys

- **Covers:** FR-25 (part 3). **Size:** L. **Files:** `keys/*`, `config/WebAuthnConfig`, `authn/passkey/*`, `oidc/ServerMetadata`, `oauth/TokenService`,
  `oauth/AccessTokenVerifier`, `config/ConsoleSettings`, `ciba/CibaNotifier`.
- **Tests:** two workspaces have different `jwks.json`; a token of one is refused by the other even with the same user id; the key job renews 50
  workspaces; a passkey from Acme does not work at Beta.
- **Done when:** login, delegation and approval work in two workspaces side by side on `*.localhost`.

```text
Workspaces, step 3 of 4: every workspace gets its own issuer, signing keys and passkey domain. Replace AgentPassProperties.issuer() in
the 7 classes that read it by the workspace's issuer. KeyService and PublicKeySource keep one key set per workspace in a map with a size
limit; keep the protection against made-up key ids and the lock that avoids pinning virtual threads. A new workspace gets its first key
when it is created. The key job handles workspaces one by one; an error in one must not stop the others. ClusterEvents messages name the workspace.
Compare tests/k6/token.js before and after, and show me the numbers.
```

<a id="wp-13"></a>
### WP-13 The database checks it too

- **Covers:** FR-25 (part 4), NFR-01. **Size:** M. **Read:** V20 and the four traps in [3.4](03-technical-design.md#34-database).
- **Files:** the row security migration, a `DataSource` wrapper, two database users in Compose, Helm and Testcontainers.
- **Tests:** with the workspace filter removed from one query on purpose, no foreign row comes back; the server's user cannot switch the rule
  off; jobs still find their rows.
- **Done when:** all tests run as the ordinary database user.

```text
Workspaces, step 4 of 4: PostgreSQL row-level security. Follow V20 and the four traps in docs/saas-guide/03-technical-design.md 3.4.
Two database users: the owner runs Flyway, an ordinary one without BYPASSRLS runs the server and all tests. Set app.workspace_id every
time a connection leaves the pool, also when it is empty. Jobs go through the workspaces one by one and log how many rows they handled.
Prove the lock works on its own: a test runs SELECT without any workspace condition and gets only its own rows.
Then measure /token with k6 before and after.
```

<a id="wp-14"></a>
### WP-14 Roles

- **Covers:** FR-26. **Size:** M. **Read:** [3.6](03-technical-design.md#36-roles).
- **Files:** `admin/AdminGuard`, `admin/Permission`, `admin/Allowed` (new), all `/admin/api` controllers, `AdminUserService`, `UserRepository`, console
  menu and buttons, page C-13.
- **Tests:** the role test (3.13); a method without the annotation is refused; support cannot reset an admin; two owners cannot remove each other
  at the same moment.
- **Done when:** the table in 3.6 is a test.

```text
Build roles (FR-26) from docs/saas-guide/03-technical-design.md 3.6 with migration V18 from 3.4. Turn the table in 3.6 into one Java
test table: every /admin/api method times five roles. A controller method without @Allowed is refused, and a test lists them. Keep is_admin
in the database for this release but stop reading it. GET /admin/api/me returns role and permissions; the console hides what is not
allowed, but the server decides. Add the Team page (C-13) with changing a role. Audit event: team.role_changed.
```

<a id="wp-15"></a>
### WP-15 Invitations

- **Covers:** FR-27, FR-32. **Size:** M. **Files:** new package `team`, pages C-13, U-16 and U-02, *Invite* on C-02, `SignupService`, `SignupController`.
- **Tests:** used twice, expired, withdrawn, other email, higher role than the inviter; a known email at sign-up gets email E-08 and the page looks
  the same; the closed rule also counts for direct API calls.
- **Done when:** both checks pass.

```text
Build invitations (FR-27) and sign-up rules (FR-32). Page U-16, emails E-07 and E-08. The token is stored as a hash; accepting is one
transaction that creates the account with a verified email and the invited role. The role is checked again when accepting: if the inviter has
lost their rights, the invitation is void. Sign-up now always answers "Check your email", in the same time, for known and unknown
addresses. Update the "Find out which emails have accounts" row in docs/threat-model.md. This changes SignupTest: explain each edit.
```

<a id="wp-16"></a>
### WP-16 Own APIs and permissions

- **Covers:** FR-28. **Size:** L. **Read:** [3.5](03-technical-design.md#35-permissions-apis-and-actions), the five steps in order.
- **Files:** new package `apis` (`ScopeRegistry`), the 20 files that use `ScopeDescriptions`, the 9 that use `ResourceServers`, `TrustedApis`, pages C-06 and U-13,
  `seed_demo.py`.
- **Tests:** a new scope works on the consent page, in tokens and in `/.well-known/openid-configuration` without a restart; deleting one in use gives
  409 and says where; a description with HTML is shown as text.
- **Done when:** `ScopeDescriptions` and `agentpass.resources` are gone and MediBot works with permissions made in the console.

```text
Move permissions and APIs into the database (FR-28). Follow the five steps in docs/saas-guide/03-technical-design.md 3.5 in order, and stop
after step 1 (an interface in front of the old classes, all tests green) so I can commit it by itself. openid, profile and email stay fixed
in code. Then migration V19, the database version with a short cache that ClusterEvents clears, and the one-time copy of the old
settings. AGENTPASS_INTROSPECTION_CLIENTS keeps working for single mode. Console page C-06. Self-registered apps may ask only for scopes
marked as low risk by the workspace.
```

<a id="wp-17"></a>
### WP-17 Own risky actions

- **Covers:** FR-29. **Size:** M. **Files:** `ciba/ActionTypes` (new) in place of `PaymentDetails`, `CibaController`, `ApprovalsController`, `BindingMessages`, pages U-15
  and C-07, MediBot.
- **Tests:** `PaymentDetailsTest` passes with the built-in type `payment`; a field too many, too few or of the wrong kind is refused; a changed value is
  refused by the API; right-to-left and invisible characters are refused.
- **Done when:** MediBot asks for a second kind of approval that exists only in the database.

```text
Make approvals general (FR-29), as "Action types" in docs/saas-guide/03-technical-design.md 3.5. ciba/PaymentDetails becomes the built-in
type "payment"; its tests must pass without changes to what they expect. Only four kinds of field. The server writes the sentence from the values;
the agent can never send its own text for a typed action. The approval page shows a table of label and value. The token and /introspect
carry the values in authorization_details (RFC 9396). Discovery lists the workspace's types. A type in use can be replaced, not edited.
```

<a id="wp-18"></a>
### WP-18 Settings and signing keys pages

- **Covers:** FR-30. **Size:** M. **Pages:** C-11, C-14. **Files:** `console/src/pages/Keys.tsx`, `Settings.tsx` (new), `AdminKeyController`.
- **Tests:** only an owner; emergency change asks for the word to be typed and explains what breaks.
- **Done when:** the "signing key leaks" steps of the README can be done by clicking.

```text
Add console pages C-11 (signing keys, over the existing /admin/api/keys) and C-14 (workspace name, sign-up rule, session length). On C-11 explain
next, active and retired in one sentence each, and lead through the emergency change step by step as in the README, "If the signing key leaks".
Owner only. Follow the patterns of console/src/pages/Agents.tsx and its test.
```

---

## Release 3: self-service

<a id="wp-20"></a>
### WP-20 Staging and production

- **Covers:** NFR-02, NFR-03, NFR-04, NFR-08. **Size:** L. **Read:** [3.12](03-technical-design.md#312-hosting-and-delivery).
- **Needs from the client:** domain, hosting account, D-02, D-03.
- **Files:** `deploy/helm/agentpass` (wildcard host, NetworkPolicy, two database users), `.github/workflows/release.yml`, `docs/runbook.md` (new).
- **Tests:** an update while `tests/e2e` runs loses no request; a restore into an empty database; a test alarm reaches your phone.
- **Done when:** a tag reaches staging by itself and production after one click, and k6 on staging has measured NFR-02.

```text
Prepare staging and production (docs/saas-guide/03-technical-design.md 3.12). First install the existing chart on a local k3d cluster and fix what
does not work: it has never run on one. Then add the wildcard host with a DNS-01 certificate, a NetworkPolicy for port 9091, request limits
at the ingress, and a release workflow: build, push, staging, tests, wait for approval, production. Write docs/runbook.md: for each alarm what it means,
what to check, what to do. Ask me before anything that costs money or touches a real account. Never put a secret in the repository.
```

<a id="wp-21"></a>
### WP-21 Public website

- **Covers:** FR-33, NFR-06, NFR-10. **Size:** L. **Read:** [2.1](02-web-pages.md#21-rules-for-every-page) and [2.2](02-web-pages.md#22-public-website).
- **Files:** new `website/` (React Router framework mode with `prerender`), a shared colour file, a CI job.
- **Tests:** every link works; the text is in the HTML without JavaScript; automatic accessibility check; script size limit.
- **Done when:** the FR-33 check passes. W-10 to W-12 stay marked DRAFT until a lawyer has checked them (D-06).

```text
Build the public website (FR-33) in website/ with React 19, TypeScript and React Router in framework mode, all pages prerendered. Pages W-01 to
W-15 in docs/saas-guide/02-web-pages.md; use the home page text from there. Move the colours of server/src/main/frontend/src/styles.css to one
shared file first. No tracking, no outside fonts, no invented customers or numbers. Keep all texts in one place per page so a second
language is possible. For the legal pages write an outline marked DRAFT: a lawyer writes them. Show me W-01 before you build the others.
```

<a id="wp-22"></a>
### WP-22 Company sign-up

- **Covers:** FR-34. **Size:** M. **Read:** [2.3](02-web-pages.md#23-creating-a-workspace).
- **Files:** `workspaces/WorkspaceSignupController`, `WorkspaceFactory` (new), pages W-13, W-14, U-17, email E-09.
- **Also:** a setting for the whole platform, `agentpass.workspaces.signup` (*new*): `open`, `invited` or `off`. Staging uses `open`. Production uses `invited`
  until a lawyer has checked the legal pages.
- **Tests:** two people take the same address at once; reserved and look-alike names; nothing is created before the click; limits; a crash in the
  middle leaves no half workspace.
- **Done when:** the FR-34 check passes with a stopwatch.

```text
Build company sign-up (FR-34) with the five steps in docs/saas-guide/02-web-pages.md 2.3. Nothing is stored in PostgreSQL before the email link
is used. WorkspaceFactory creates the workspace, its first signing key, the built-in action type "payment", and the owner in one transaction.
The first login goes on to a passkey or 2-step login and cannot be skipped. Reserved addresses in one list with a test. Limits per IP and
per email. The setting agentpass.workspaces.signup (open, invited, off) is checked on the server; invited means a list of allowed emails kept by the
operator. Audit event: workspace.created.
```

<a id="wp-23"></a>
### WP-23 Get started and dashboard

- **Covers:** FR-35, FR-36. **Size:** M. **Files:** `admin/DashboardController`, `audit/AuditQueries`, pages C-01, C-03, C-04, C-05, C-08, email E-11.
- **Tests:** each step ticks itself from real events; numbers equal a count by hand; a workspace with a million log rows answers in under a second.
- **Done when:** three developers you know log in a first user within 30 minutes. Watch them, and do not help.

```text
Build the console home page (FR-35, FR-36), page C-01 in docs/saas-guide/02-web-pages.md. The five get-started steps are read from the audit log,
never stored separately. Dashboard numbers come from one endpoint, cached for 60 seconds per workspace. Check the query plans with a million
audit rows and add an index if needed. Every number links to the filtered list behind it. Also build C-03 (one user) and C-08
(approval history from the audit log), copy-ready settings on the Apps page (C-04), and on the Agents page (C-05) a warning 14 days before the end date,
with Renew and email E-11 to the owner, sent once.
```

<a id="wp-24"></a>
### WP-24 Python SDK

- **Covers:** FR-38. **Size:** M. **Read:** [3.14](03-technical-design.md#314-sdks).
- **Files:** new `sdks/python`, then MediBot uses it.
- **Tests:** all checks of `medibot/mcp-server/tests/test_auth.py` pass against the package; contract test against a real AgentPass.
- **Done when:** MediBot has no login or token code of its own.

```text
Make the Python SDK (FR-38) in sdks/python out of MediBot's code, following the table in docs/saas-guide/03-technical-design.md 3.14. Move the code
together with its tests, then make it general: no doctor, no LKR. Synchronous and async. Few dependencies. Then change MediBot and its tool
server to use the package; their tests must stay green. Do not publish it anywhere: I decide the name and do that.
```

<a id="wp-25"></a>
### WP-25 TypeScript SDK

- **Covers:** FR-38. **Size:** M. **Files:** new `sdks/typescript`, a sample app.
- **Tests:** the same contract tests as Python; runs on Node.js 22 and newer; refuses to run with a secret in a browser.
- **Done when:** the FR-38 check passes.

```text
Make the TypeScript SDK (FR-38) in sdks/typescript with the same names and the same behaviour as sdks/python. Use the platform's fetch and
WebCrypto; use the "jose" library for tokens. Accept ES256 only. Run the same contract tests. Add a small sample web app that logs a user in,
for the quick start. Do not publish it.
```

<a id="wp-26"></a>
### WP-26 Developer documentation

- **Covers:** FR-37. **Size:** M. **Read:** [2.6](02-web-pages.md#26-developer-documentation).
- **Files:** `website/` pages DOC-01 to DOC-12, a test that runs the examples.
- **Done when:** every example runs in CI, and someone new finishes DOC-02 without asking.

```text
Write the developer documentation (FR-37), pages DOC-01 to DOC-12 in docs/saas-guide/02-web-pages.md 2.6. Simple English, one task per page. Every
code example lives in a file that a test runs against AgentPass in Docker, and the page includes that file. For DOC-11 collect all error and
code values from the server's source with a script, and let a test fail when one is missing on the page.
```

<a id="wp-27"></a>
### WP-27 Approvals on the phone

- **Covers:** FR-39. **Size:** M. **Files:** web app manifest, service worker, `ciba/CibaNotifier` (web push beside ntfy), pages U-14, U-15.
- **Tests:** on a real iPhone and a real Android phone; the message holds no details; an old subscription is removed; the service worker never
  stores a page with personal data.
- **Done when:** the FR-39 check passes on both phones.

```text
Make approvals work on the phone (FR-39): an installable web app and Web Push for /approve. The message says only "An AI agent is waiting for
your approval", as CibaNotifier does today. Each workspace has its own VAPID key, encrypted with SecretBox. Push addresses come from the browser, so
send only to a list of known push services. The service worker handles push only and caches nothing. Ask for permission after a click, with
an explanation. If a person has no phone registered, send email E-10. The ntfy setting keeps working.
```

<a id="wp-28"></a>
### WP-28 Profile, privacy and own look

- **Covers:** FR-40, FR-41, NFR-07. **Size:** L. **Read:** [3.11](03-technical-design.md#311-privacy); pages U-07, U-11, U-12, C-02, C-14.
- **Files:** `authn/AccountController`, `oidc/UserInfoController`, new migration (`users.name`, workspace look), user pages.
- **Tests:** the export holds data from every table that has a user id (a test compares it with the schema); an owner of agents or the last owner cannot
  delete themselves; a logo with a script inside is refused.
- **Done when:** both checks pass.

```text
Build profile and privacy (FR-41) and the workspace's look (FR-40). Name in the profile scope: the consent page already promises it. Export as one
JSON file after a fresh login; a test finds all tables with a user id in the schema and fails when the export misses one. Deleting
an account needs a fresh login and the typed email. Look: a name, a colour whose contrast is checked, and a logo as PNG or WebP that the server
decodes and saves again, never SVG. Logos come from our own address, so the content security policy stays as it is.
Split the account page into the tabs of U-07. Show name and last login on C-02.
```

---

## Release 4: business

<a id="wp-30"></a>
### WP-30 A master key that can be changed

- **Covers:** NFR-05. **Size:** M. **Files:** `keys/SecretBox`, `config/MasterKey`, a background job.
- **Tests:** old values still open; both keys at once; a stop in the middle; the old key can be removed when the job reports zero.
- **Done when:** the change is practised on staging and in `docs/runbook.md`.

```text
Make the master key replaceable. Today SecretBox output is IV + data + tag, without a key number. Add a version byte and key number to new
values and keep reading the old format. AGENTPASS_MASTER_KEY may come with AGENTPASS_MASTER_KEY_PREVIOUS. A job re-encrypts signing
keys, 2-step secrets, provider and webhook secrets in small steps and reports how many are left. Be careful: an old value has no marker, so
decide by trying to decrypt, not by guessing from the first byte. Write the steps into the runbook.
```

<a id="wp-31"></a>
### WP-31 Security review, and the outside test

- **Covers:** NFR-05. **Size:** M for the own review. The outside test **needs from the client:** money, D-07.
- **In the plan (weeks 10 and 12):** your own review in two parts. For each row of `docs/threat-model.md` and of 3.10: attack it by hand, then write the test.
  Your own review does not replace the outside test: nobody sees their own blind spots.
- **After the handover, before the first paying customer:** choose a tester; give them staging with two workspaces, all roles and `docs/threat-model.md`; ask especially for crossing between
  workspaces, password reset, approvals and webhooks; fix; let them check again; publish a short summary on W-05. Add `/.well-known/security.txt`.
- **Done when:** no High or Critical finding of the own review is open. NFR-05 is met only after the outside test.

For the own review:

```text
Review the security of <area> as an attacker who has an account at Acme and wants the data of Beta. Read docs/threat-model.md and section 3.10 of
docs/saas-guide/03-technical-design.md. Give me a table: attack, exact request, what happens, how bad. Change no code yet. Only list what you can
show with a request or a failing test, and list separately what you could not check.
```

For the report of an outside tester:

```text
Here is the report of the outside security test: <paste>. For each finding: can you reproduce it with a failing test, what is the cause, does the same
mistake exist elsewhere? Give me the table first. Then fix them, most serious first, one change per finding, each with its test. Add each to
docs/threat-model.md. Do not call a finding wrong without a test that shows it.
```

<a id="wp-32"></a>
### WP-32 Plans, limits and usage

- **Covers:** FR-42, FR-44. **Size:** M. **Read:** [3.9](03-technical-design.md#39-billing).
- **Files:** new package `billing` (`Plan`, `Limits`, `UsageJob`), migration V21, page C-15.
- **Tests:** at the limit adding is refused with a clear message, **login still works**; two adds at once do not pass the limit; the job gives the same
  numbers when run twice.
- **Done when:** both checks pass.

```text
Build plans, limits and usage (FR-42, FR-44) with migration V21. Plans are in code, limits per workspace can be raised by the operator. Limits stop
adding agents, team members and webhooks. They never stop a login or a token: write a test that proves it. Active people are counted at night
from login.success in the audit log, each person once a month. The usage page warns at 80%.
```

<a id="wp-33"></a>
### WP-33 Payment

- **Covers:** FR-43. **Size:** M. **Needs from the client:** D-04, D-05. **Files:** `billing/BillingProvider` and one implementation, pages C-15 and W-04, email E-12.
- **Tests:** in the provider's test mode: buy, change, failed card, cancel, refund; a false signature; the same message twice; an older message
  after a newer one.
- **Done when:** the FR-43 check passes in test mode. A real purchase and a real refund follow when the client has an account (D-05).

```text
Connect <provider> behind the BillingProvider interface in docs/saas-guide/03-technical-design.md 3.9. Read the provider's current documentation
first and tell me what the interface cannot express. Only signed messages change a plan; each message id is handled once; an older one never
overwrites a newer one. A nightly job compares our subscriptions with the provider's and reports differences. An unpaid bill follows the rule in 3.9.
Test mode only. Keys come from environment variables.
```

<a id="wp-34"></a>
### WP-34 Platform admin

- **Covers:** FR-45, FR-49. **Size:** M. **Read:** [2.7](02-web-pages.md#27-platform-admin). **Files:** new package `platform`, pages P-01 to P-05.
- **Tests:** a customer's owner gets 404 for every `/platform/api` address; the operator sees no user data without the owner's yes; access ends after an
  hour; every step is in the logs of both sides.
- **Done when:** the FR-45 check passes. A status page at another company and a support mailbox exist.

```text
Build the platform admin (FR-45), pages P-01 to P-05. Only team members of the operator's own workspace may use it, with a strong login. It
shows numbers and never a customer's users. Support access: the operator asks, the customer's owner accepts for one hour, both audit logs show each
step, and the operator then has the support role there, nothing more. This crosses workspaces on purpose: put it in one class, and list every query that
does so.
```

<a id="wp-35"></a>
### WP-35 Webhooks

- **Covers:** FR-46. **Size:** M. **Files:** new package `webhooks`, `web/OutgoingGuard`, migration V22, pages C-12, DOC-10.
- **Tests:** addresses that lead to `127.0.0.1`, `10.0.0.0/8`, `169.254.169.254`, IPv6 local, and a name that changes between check and call; a redirect; a
  slow receiver does not hold up others; switched off after 3 days of failing, with an email.
- **Done when:** the FR-46 check passes and both SDKs can check a signature.

```text
Build webhooks (FR-46) with migration V22. Sign as the Standard Webhooks specification says (webhook-id, webhook-timestamp, webhook-signature):
read it first. Events are written in the same transaction, sent by a job like the one for email. web/OutgoingGuard is the only way out: https
only, resolve once, refuse every address that is not public, connect to exactly that address, no redirects, 5 seconds, small answers.
WP-41 and WP-46 will use the same guard. The body holds ids, not personal data.
```

<a id="wp-36"></a>
### WP-36 Log retention and export

- **Covers:** FR-47, FR-57. **Size:** M. **Read:** V23 in [3.4](03-technical-design.md#34-database). **Needs:** D-08.
- **Files:** migration V23, `audit/AuditPartitionJob`, export on page C-10.
- **Tests:** a row still cannot be changed or deleted, also through a month's own table; next months exist two ahead; an alarm when not; a CSV cell that
  starts with `=` is harmless in a spreadsheet; an export of a million rows needs little memory.
- **Done when:** practised on a copy of production data, with the time it took written down.

```text
Build log retention (FR-47) with migration V23, plus the export and the clean-up of unused self-registered apps (FR-57). Read the warnings below V23. The
job makes the next two months, with trigger and row security, and raises a metric that alarms when next month is missing. Old months are written to
object storage, checked by count and hash, and only then dropped. The export is written row by row. Escape cells that begin with = + - or @.
Test the migration on a database with 5 million rows and tell me how long the log was locked.
```

<a id="wp-37"></a>
### WP-37 Closing a workspace

- **Covers:** FR-48. **Size:** S. **Files:** `workspaces/WorkspaceClosing`, page C-14, email E-13.
- **Tests:** login stops at once; restoring brings everything back; after 30 days a test looks for the workspace's id in every table.
- **Done when:** the FR-48 check passes.

```text
Build closing a workspace (FR-48). The owner downloads everything, types the workspace's name, and it becomes "closing": logins and tokens stop,
data stays for 30 days, the owner can restore it. Then a job deletes it table by table in the right order. Audit rows stay until their month is
dropped, as docs/saas-guide/03-technical-design.md 3.11 says. A test searches every table with workspace_id for what is left. The address is not
given to anyone else for a year.
```

---

## Release 5: enterprise

In the plan these are weeks 10 to 12. If time runs out, they are the first to wait ([4.6](04-release-plan.md#46-when-a-week-does-not-finish)).

<a id="wp-40"></a>
### WP-40 Google and GitHub login

- **Covers:** FR-18. **Size:** M. **Files:** new package `sso`, migration V24, pages U-01, C-14.
- **Tests:** same email but another `subject` never joins; unverified email from the provider; `state` and `nonce` replay; provider down.
- **Done when:** the FR-18 check passes.

```text
Add login with Google and GitHub (FR-18), migration V24. AgentPass is now itself an OpenID client: code flow, PKCE, state, nonce, all checked. People
are found by the provider's subject, never by email. If an account with that email exists, the person must log in to it once before the two are joined.
GitHub is not OpenID Connect: read its API for verified emails. 2-step login of the workspace still applies.
```

<a id="wp-41"></a>
### WP-41 Company login with OpenID Connect

- **Covers:** FR-50. **Size:** M. **Files:** `sso/OidcProvider`, `sso/WorkspaceDomains`, page C-14.
- **Tests:** domain not proven; provider's address points at our network; the owner's way in when the provider is down.
- **Done when:** it works with two real providers.

```text
Add company login with OpenID Connect (FR-50) on top of WP-40. A workspace proves its domain with a DNS TXT record; then people with that domain go to
the company's login. All outgoing calls use web/OutgoingGuard. The workspace may require company login for everybody except owners, who
always keep their own strong login. Offer a "Test" button that shows what the provider sent, without secrets.
```

<a id="wp-42"></a>
### WP-42 Company login with SAML

- **Covers:** FR-50. **Size:** L. **Files:** `sso/saml`, with Spring Security's SAML 2 support (ADR 0015).
- **Tests:** changed, unsigned, replayed, too old and wrapped answers; XML with outside references; certificate change.
- **Done when:** it works with two real providers and every attack test is refused. The outside tester looks here first.

```text
Add SAML login (FR-50) with Spring Security's SAML 2 library. Do not write any XML signature code. Only signed assertions, audience and
time checked, each assertion once, no logins started by the provider. Write an attack test for each point in the OWASP SAML cheat sheet. Two
certificates at a time, so a change does not lock people out.
```

<a id="wp-43"></a>
### WP-43 Automatic staff list (SCIM)

- **Covers:** FR-51. **Size:** M. **Files:** new package `scim`. **Tests:** the test tools of two real providers; removing a person ends their tokens at once.
- **Done when:** the FR-51 check passes.

```text
Add SCIM 2.0 for users (FR-51), only what Microsoft Entra ID and Okta really use: read their current documentation first and list the calls. A token per
workspace, stored as a hash. "active: false" does the same as Disable in the console, through the same service method. A person with a role in the
team is never created or raised by SCIM.
```

<a id="wp-44"></a>
### WP-44 Own domain

- **Covers:** FR-52. **Size:** M. **Tests:** domain not pointed at us; taken by two workspaces; certificate renewal.
- **Done when:** the FR-52 check passes and existing people can still log in after the change.

```text
Add own domains (FR-52) with workspaces.custom_host. Warn clearly before the switch: the issuer changes, so all tokens end and every app needs the new
address. Passkeys belong to one domain: check whether WebAuthn Related Origin Requests are supported widely enough today to keep them; if
not, tell people to add new ones first. Certificates through cert-manager, only after the DNS check has passed.
```

<a id="wp-45"></a>
### WP-45 Logout everywhere

- **Covers:** FR-53. **Size:** M. **Files:** `oidc/LogoutController`, `oidc/BackChannelLogout`, `Client`, page U-18.
- **Tests:** `id_token_hint` of another person or workspace; an address that is not registered; a receiver that does not answer.
- **Done when:** the FR-53 check passes with the sample app.

```text
Add OpenID logout (FR-53): RP-Initiated Logout and Back-Channel Logout. Read both specifications first. Logout addresses are registered per app and
compared exactly like redirect addresses (web/ExactUrls). Without a valid id_token_hint ask the person first. Back-channel calls go out by a job
through web/OutgoingGuard. Add the sid claim and list the new abilities in discovery.
```

<a id="wp-46"></a>
### WP-46 Client ID Metadata Documents

- **Covers:** FR-54. **Size:** M. **Files:** `oauth/MetadataDocuments`, `ClientAuthenticator`, `ConsentPage.tsx`.
- **Tests:** the outgoing guard's tests again; a document that names another id; too large; changes between two logins.
- **Done when:** a current MCP app logs in without registering.

```text
Add Client ID Metadata Documents for MCP apps (FR-54). Read the current MCP authorization specification and the draft it names. Fetch through
web/OutgoingGuard, small size limit, cache with an upper and a lower limit. Such an app gets the same few rights as a self-registered one
(POST /register), and the consent page shows the host name with the same warning. Advertise it in discovery.
```

<a id="wp-47"></a>
### WP-47 OpenID certification

- **Covers:** FR-55. **Size:** S, if D-01 is yes. **Files:** `AuthorizeRequestValidator`, `tests/conformance`.
- **Done when:** all modules pass. Sending the results in is a decision of the client: check the fee and the conditions first.

```text
Prepare OpenID certification (FR-55, FA-40). For confidential apps only, an owner may allow a login without PKCE and without nonce; the default
stays as it is, and the console explains the risk. Then run tests/conformance and compare with tests/conformance/final. List each warning and
whether it stops certification. Check whether RS256 is needed for the profile we want.
```

<a id="wp-48"></a>
### WP-48 API keys for automation

- **Covers:** FR-56. **Size:** M. **Files:** `team/ApiKeys`, `AdminGuard`, page C-16.
- **Tests:** the role test again with keys; an expired and a removed key; a key can never make another key or change roles.
- **Done when:** a script registers an agent and the audit log names the key.

```text
Add API keys for /admin/api (FR-56). A key has a name, a role up to developer or auditor, and an end date of at most a year. It is shown once and stored
as a hash, with a fixed prefix so secret scanners can find it. It goes in the Authorization header; requests with a key need no CSRF token and
never use a session. A key can do nothing with keys, roles, billing or signing keys. The audit log names the key, not a person.
```
