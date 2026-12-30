# 4. The plan: 13 weeks

From **Monday 4 January to Sunday 4 April 2027**. One person with AI, 60 hours a week, one handover at the end: **Saturday 3 April**.
Sunday 4 April is the reserve day.

All 44 work packages are in it, and with them every requirement of [part 1](01-requirements.md). How each requirement is
proved, and how the product changes hands, is in [part 7](07-handover-plan.md).

## 4.1 Does it fit?

**Only if the work goes as estimated. There is no spare time.** Read this before you start, and tell the client.

| | Hours |
|---|---|
| You have: 13 weeks of 60 hours | **780** |
| Needed, if every package goes well | 675 |
| Needed, as planned here (middle of the estimate) | **780** |
| Needed, if every package takes its longest | 941: about 2.7 weeks too much, so the end is around 22 April |

- The sizes come from the pace of version 1. Nobody has built these parts yet, so the truth shows after a few weeks. That is why there
  are three checkpoints ([4.6](#46-when-a-week-does-not-finish)).
- Public holidays, illness and exams are **not** taken out. Each lost day moves the end by a day.
- 60 hours a week for 13 weeks is hard, and tired people make mistakes in login code. Keep Sundays free. If you notice that you accept
  AI code without understanding it, stop for that day.

**Four things cannot be finished with what is available** (domain and hosting: yes; payment account, outside security test, lawyer: no):

| What | What you get in these 13 weeks | What is missing |
|---|---|---|
| Payment (FR-43) | Everything works in the provider's **test mode** | A real account. Until then nobody can really pay |
| Outside security test (NFR-05) | Two own reviews, weeks 10 and 12 | An independent tester. **Until then: no paying customers** |
| Legal pages (W-10 to W-12) | The pages, marked **DRAFT** | A lawyer. **Until then: invited testers only**, no open sign-up in production |
| 99.9% available (NFR-03) | Measured every minute from week 5 | It is a promise about months. Eight weeks are a start, not proof |

These are not faults of the plan. They are decisions of the client, and they stand in the handover paper.

## 4.2 The 13 weeks on one page

```mermaid
gantt
  dateFormat YYYY-MM-DD
  axisFormat %d %b
  tickInterval 2week
  section Core
  Version 1, recovery (WP-00 to 08)       :a1, 2027-01-04, 5d
  Workspaces (WP-10 to 13)                :crit, a2, 2027-01-08, 12d
  Roles, own permissions, actions (14-18) :a3, 2027-01-20, 13d
  section Self-service
  Staging, production (WP-20)             :b1, 2027-01-21, 14d
  Website, sign-up, dashboard (21-23)     :b2, 2027-02-04, 9d
  SDKs, documentation, phone (24-27)      :b3, 2027-02-11, 9d
  Profile, privacy, look (28)             :b4, 2027-02-19, 5d
  section Business
  Master key, plans, payment (30-34)      :c1, 2027-02-23, 9d
  Webhooks, log, closing (35-37)          :c2, 2027-03-04, 5d
  section Enterprise
  Google, GitHub, company login (40-42)   :d1, 2027-03-09, 10d
  Logout, keys, MCP, SCIM, domain (43-48) :d2, 2027-03-12, 14d
  section Prove
  Own security review 1                   :crit, e1, 2027-03-08, 2d
  Own security review 2                   :crit, e2, 2027-03-26, 2d
  Final check and handover                :crit, e3, 2027-03-29, 6d
```

| Week | Starts | Name | Red | At the end you can show |
|---|---|---|---|---|
| 1 | 4 January | Close version 1, add recovery, start workspaces | | Forgot password, by email |
| 2 | 11 January | Separate the companies, part 1 | **Red** | Two companies side by side |
| 3 | 18 January | Separate the companies, part 2. Roles | **Red** | Staging on the internet · *checkpoint 1* |
| 4 | 25 January | Own permissions and own risky actions | | "Send contract" approved on the phone |
| 5 | 1 February | Production and the website | | The website, a restore, an alarm |
| 6 | 8 February | A stranger can sign up | | Sign-up in 3 minutes · *checkpoint 2* |
| 7 | 15 February | Documentation, phone, profile | **Red** | A developer starts without help |
| 8 | 22 February | Privacy, master key, plans | | Delete my account, limits |
| 9 | 1 March | Business | **Red** | Payment in test mode, webhooks · *checkpoint 3* |
| 10 | 8 March | First security review. Social and company login | | Log in with Google and a company account |
| 11 | 15 March | SAML and API keys | **Red** | SAML, a script with a key |
| 12 | 22 March | Last functions, second review, freeze | **Red** | Everything is built |
| 13 | 29 March | Prove it, document it, hand it over | | The signed handover |

**Every week is full.** Red means more than full: a delay there moves everything behind it, or the work is dangerous, or it depends on other
people. In a red week, plan nothing else, not even small favours.

**Why this order?**

1. Separating the companies comes first, because it changes almost every table and every page after it.
2. Staging starts in week 3, because the Helm chart has never run on a cluster. Surprises there must come early.
3. Webhooks (WP-35) come before company login, logout and MCP documents, because all four use the same guard for outgoing calls.
4. The optional things are last, so a delay hits what hurts least.

## 4.3 What must be there from outside

| Until | What | Who | Without it |
|---|---|---|---|
| 5 January | Domain and DNS account (D-02), hosting account (D-03) | Client pays, you set up | Week 3 stops |
| 5 January | Free test account at a payment provider (D-05). Check that it opens without company papers | You | FR-43 stays open |
| 5 January | A second person with access (D-10) | Client | You are the only one who can repair it |
| 29 January | How long the log is kept (D-08), the plans and limits (D-04) | Client | The proposals in 3.9 and 6.3 are used |
| 5 February | Three developers for one hour each, in week 7 | You ask friends | FR-35 is not proved |
| 5 February | An iPhone and an Android phone for two days, in week 7 | You borrow | FR-39 is half proved |
| 5 March | Login apps at Google and GitHub; test accounts at two company login providers with OpenID Connect, SAML and SCIM. Check what is free | You | FR-18, FR-50, FR-51 are not proved |
| 19 March | Yes or no to the certification exception (D-01) | Client | FR-55 stays open |
| 2 April | Two hours for the acceptance session, one hour on 3 April | Client | No handover |

## 4.4 How a week runs

| When | What |
|---|---|
| **Monday to Saturday** | 10 hours: 2 blocks of 4 hours for building, 2 hours for reading, trying and writing down |
| **Each package** | One branch, one pull request. Paste its prompt from [part 5](05-work-packages.md); let the AI plan first; read the plan |
| **Before each commit** | Read the change. Ask "explain this to me" for what you do not understand. You commit, not the AI |
| **Each evening** | CI green, or the next day starts with that. Three words: *done, open, blocked* |
| **Saturday, last 2 hours** | The gate of the week. Tag `v2.0.0-beta.N` from week 5 on |
| **Sunday** | Free |

**The hours of a package include its tests**, its page texts, its threat model rows and trying it by hand. A package is finished when the
list in [6.1](06-acceptance-and-risks.md#61-when-is-something-finished) is true, not when the code exists.

## 4.5 Week by week, task by task

"Day" is where the task falls when everything goes as planned. If a task is done early, start the next one.

### Week 1: Close version 1, add recovery, start workspaces

**4 January to 10 January**

**Goal:** Version 1 is tagged and safe. People get back into their account by themselves. The first step to many companies is done.

| Task | Day | Package | What to do | Hours | Finished when |
|---|---|---|---|---|---|
| 1.1 | Mon | — | **Order what takes time:** buy the domain (D-02), open the hosting account and the DNS account (D-03), open a free test account at a payment provider (D-05), name the second person with access (D-10), send the client the list in [7.4](07-handover-plan.md#74-what-stays-open-on-the-last-day) | 2 | Domain and accounts exist; the client has the list in writing |
| 1.2 | Mon | [WP-00](05-work-packages.md#wp-00) | Write `docs/development-rules.md`, the rules for everyone who changes the code | 2 | Someone new answers "What are the rules here?" from that file alone |
| 1.3 | Mon | [WP-01](05-work-packages.md#wp-01) | Make CI green on GitHub. Write down the answers for FA-29, FA-31 and FA-40 | 3 | All jobs green on `main` |
| 1.4 | Mon | [WP-02](05-work-packages.md#wp-02) | Start from a fresh clone on another computer, run the demo once with a real phone, tag `v1.0.0` | 3 | You can always go back to a working version |
| 1.5 | Tue | [WP-03](05-work-packages.md#wp-03) | A full Redis answers 503 (FA-38) | 2 | Login and `/introspect` answer 503 with `Retry-After` |
| 1.6 | Tue | [WP-04](05-work-packages.md#wp-04) | Migration V16, the outbox, the sending job, Mailpit, ADR 0006 | 6 | Mail server off, then on: the email still arrives |
| 1.7 | Tue–Wed | [WP-05](05-work-packages.md#wp-05) | Forgot password: all 7 rules, pages U-01, U-04, U-05, emails E-01 and E-03 | 6 | Each rule has a test; sessions in other browsers end |
| 1.8 | Wed | [WP-06](05-work-packages.md#wp-06) | Verify the email address: page U-06, email E-02 | 4 | `/userinfo` says verified after the click, not before |
| 1.9 | Wed–Thu | [WP-07](05-work-packages.md#wp-07) | Recovery codes: pages U-03 and U-08, email E-06 | 4 | You log in without the phone, once per code |
| 1.10 | Thu | [WP-08](05-work-packages.md#wp-08) | Change password (U-09), security notices (E-04, E-05) | 4 | A wrong current password counts as a failed login |
| 1.11 | Thu | — | All tests again, upgrade a 1.0 database to 1.1, tag `v1.1.0` | 2 | The old login still works on the upgraded database |
| 1.12 | Thu–Fri | [WP-10](05-work-packages.md#wp-10) | Migration V17, the default workspace, ADR 0007. Save a version 1 database and write the upgrade test | 8 | Old passwords, passkeys, tokens, apps and log rows still work |
| 1.13 | Fri–Sat | [WP-10](05-work-packages.md#wp-10) | `WorkspaceContext`, `WorkspaceFilter`, the modes single and multi | 8 | All old tests pass unchanged; an unknown host gets 404 |
| 1.14 | Sat | [WP-11](05-work-packages.md#wp-11) | Write the isolation test **first**: it reads all endpoints from Spring. ADR 0008 | 4 | It fails for every endpoint. That is right today |
| 1.15 | Sat | — | **Saturday gate** (below), merge, staging, three lines in `docs/notes.md` | 2 | The gate passes |

**Saturday gate:** Stop the mail server, ask for a reset link, start it again, and finish the reset. Then start `v1.0.0` data on the new code.

**Requirements finished this week:** FR-19, FR-20, FR-21, FR-22, FR-23, FR-24, FR-31, NFR-09.

### Week 2: Separate the companies, part 1

**11 January to 17 January** · **RED WEEK**: Everything after this week stands on it, and nothing in it can be left out.

**Goal:** Users, apps, sessions, tokens and keys belong to exactly one workspace.

| Task | Day | Package | What to do | Hours | Finished when |
|---|---|---|---|---|---|
| 2.1 | Mon | [WP-11](05-work-packages.md#wp-11) | All entities get `@TenantId`. Prove with tests that `findById`, delete and lock queries respect it | 10 | A row of Beta is never found from Acme |
| 2.2 | Tue | [WP-11](05-work-packages.md#wp-11) | The five classes with plain SQL and `ClientCache`: add the workspace by hand | 8 | Each has a test with two workspaces |
| 2.3 | Tue–Wed | [WP-11](05-work-packages.md#wp-11) | Sessions, cookies (`__Host-` prefix in multi mode), login limits, login codes, refresh tokens, approval tickets | 10 | The isolation test passes for **every** endpoint |
| 2.4 | Wed–Thu | [WP-12](05-work-packages.md#wp-12) | The issuer comes from the workspace in the 7 classes that read it | 8 | Each workspace has its own discovery page |
| 2.5 | Thu–Fri | [WP-12](05-work-packages.md#wp-12) | Own signing keys: `KeyService`, `PublicKeySource`, the key job, `ClusterEvents` | 12 | A token of Acme is refused by Beta; one broken workspace does not stop the key job |
| 2.6 | Fri–Sat | [WP-12](05-work-packages.md#wp-12) | Passkeys belong to the workspace's address | 10 | A passkey from Acme does nothing at Beta |
| 2.7 | Sat | — | **Saturday gate** (below), merge, staging, three lines in `docs/notes.md` | 2 | The gate passes |

**Saturday gate:** Open `acme.localhost` and `beta.localhost` side by side. Try to get from one into the other for 30 minutes: cookie, token, id in the address.

### Week 3: Separate the companies, part 2. Roles

**18 January to 24 January** · **RED WEEK**: WP-13 is the lock that decides whether a second company may be let in.

**Goal:** PostgreSQL refuses foreign rows by itself. The team has roles. Staging exists.

| Task | Day | Package | What to do | Hours | Finished when |
|---|---|---|---|---|---|
| 3.1 | Mon | [WP-12](05-work-packages.md#wp-12) | k6 on `/token` before and after; login, delegation and approval in two workspaces | 2 | The numbers are written down |
| 3.2 | Mon | [WP-13](05-work-packages.md#wp-13) | Two database users in Compose, Helm and Testcontainers | 6 | All tests run as the ordinary user |
| 3.3 | Mon–Tue | [WP-13](05-work-packages.md#wp-13) | Migration V20 (row-level security, default workspace removed) and the `DataSource` wrapper | 6 | `SELECT` without a condition returns only own rows |
| 3.4 | Tue | [WP-13](05-work-packages.md#wp-13) | Jobs go through the workspaces one by one; k6 again | 4 | Take the filter out of one query on purpose: still no foreign row |
| 3.5 | Tue–Wed | [WP-14](05-work-packages.md#wp-14) | Migration V18, `@Allowed`, `AdminGuard`, the role test, ADR 0009 | 10 | The table in 3.6 is a test: every method, five roles |
| 3.6 | Wed–Thu | [WP-14](05-work-packages.md#wp-14) | Page C-13 (Team); the console hides what a role may not do | 6 | Two owners cannot remove each other at the same moment |
| 3.7 | Thu–Fri | [WP-20](05-work-packages.md#wp-20) | Install the Helm chart on a local k3d cluster and repair it. It has never run on one | 8 | Login works on k3d |
| 3.8 | Fri | [WP-20](05-work-packages.md#wp-20) | Staging server: k3s, `*.staging` address, wildcard certificate, secrets, test-only email | 8 | Two workspaces open with https from your phone |
| 3.9 | Sat | [WP-15](05-work-packages.md#wp-15) | Invitations on the server: create, withdraw, accept; email E-07 | 8 | Used twice, expired, wrong email, higher role: all refused |
| 3.10 | Sat | — | **Saturday gate** (below), merge, staging, three lines in `docs/notes.md` | 2 | The gate passes |

**Saturday gate:** The isolation test and the role test are green **as the ordinary database user**. From now on a second real workspace is allowed. Do checkpoint 1 in [4.6](#46-when-a-week-does-not-finish).

**Requirements finished this week:** FR-25, FR-26, NFR-01.

### Week 4: Own permissions and own risky actions

**25 January to 31 January**

**Goal:** A company makes its own APIs, permissions and approvals in the console, without a new release from you.

| Task | Day | Package | What to do | Hours | Finished when |
|---|---|---|---|---|---|
| 4.1 | Mon | [WP-15](05-work-packages.md#wp-15) | Pages U-16 and U-02, *Invite* on C-02, the three sign-up rules, email E-08 | 8 | Sign-up looks the same for a known and an unknown email |
| 4.2 | Mon–Tue | [WP-16](05-work-packages.md#wp-16) | Put the interface `ScopeRegistry` in front of the old classes. Commit this alone | 6 | Nothing changed for the user; all tests green |
| 4.3 | Tue–Wed | [WP-16](05-work-packages.md#wp-16) | Migration V19, the version from the database, a short cache, copy the old settings, ADR 0010 | 10 | A new scope works without a restart |
| 4.4 | Wed–Thu | [WP-16](05-work-packages.md#wp-16) | Consent page (U-13), discovery, self-registered apps, `seed_demo.py`, MediBot | 8 | `ScopeDescriptions` and `agentpass.resources` are gone |
| 4.5 | Thu | [WP-16](05-work-packages.md#wp-16) | Page C-06 (APIs and permissions) | 8 | Deleting a scope in use says where it is used |
| 4.6 | Fri | [WP-17](05-work-packages.md#wp-17) | `ActionTypes` in place of `PaymentDetails`; page U-15 as a table | 10 | `PaymentDetailsTest` passes with the built-in type |
| 4.7 | Sat | [WP-17](05-work-packages.md#wp-17) | Page C-07 (Action types). MediBot asks for a second kind of approval | 6 | That kind exists only in the database |
| 4.8 | Sat | — | Care: update libraries, small repairs, read the warnings of the month | 2 | CI green after the updates |
| 4.9 | Sat | — | **Saturday gate** (below), merge, staging, three lines in `docs/notes.md` | 2 | The gate passes |

**Saturday gate:** Make the permission "Send contracts" and an action "Send contract {number} to {name}" in the console, and approve it on your phone.

**Requirements finished this week:** FR-27, FR-28, FR-29, FR-32.

### Week 5: Production and the website

**1 February to 7 February**

**Goal:** A tag goes to staging and, after your click, to production. The public website stands.

| Task | Day | Package | What to do | Hours | Finished when |
|---|---|---|---|---|---|
| 5.1 | Mon | [WP-18](05-work-packages.md#wp-18) | Page C-11 (Signing keys) with the emergency steps | 8 | The "signing key leaks" steps work by clicking |
| 5.2 | Mon–Tue | [WP-18](05-work-packages.md#wp-18) | Page C-14 (Settings): name, sign-up rule, session length | 8 | Only an owner can save |
| 5.3 | Tue–Wed | [WP-20](05-work-packages.md#wp-20) | Production: managed PostgreSQL and Redis, two copies of the server, network rules, request limits | 6 | Login works at the real domain |
| 5.4 | Wed | [WP-20](05-work-packages.md#wp-20) | `release.yml`: build, staging, tests, wait for your click, production, way back | 4 | An update during `tests/e2e` loses no request |
| 5.5 | Wed–Thu | [WP-20](05-work-packages.md#wp-20) | Alarms to your phone, `docs/runbook.md`, first restore, k6 on staging with 100 workspaces | 6 | NFR-02 is measured; the restore time is written down |
| 5.6 | Thu | [WP-21](05-work-packages.md#wp-21) | Shared colours, the frame of `website/`, page W-01, ADR 0011 | 8 | You like W-01 on a phone and with JavaScript off |
| 5.7 | Fri | [WP-21](05-work-packages.md#wp-21) | Pages W-02 to W-05, W-08, W-09, W-15 | 10 | Everything they say is true today |
| 5.8 | Sat | [WP-21](05-work-packages.md#wp-21) | W-06 (demo workspace, emptied every night), W-07 (contact), W-10 to W-12 as **DRAFT** | 8 | The contact form sends one email and has a limit |
| 5.9 | Sat | — | **Saturday gate** (below), merge, staging, three lines in `docs/notes.md` | 2 | The gate passes |

**Saturday gate:** Restore last night's copy into an empty database, with a stopwatch. Send a test alarm. From today the outside check runs every minute (NFR-03).

**Requirements finished this week:** FR-30, NFR-02, NFR-04, NFR-08.

### Week 6: A stranger can sign up

**8 February to 14 February**

**Goal:** From the home page to an own console in under 3 minutes.

| Task | Day | Package | What to do | Hours | Finished when |
|---|---|---|---|---|---|
| 6.1 | Mon | [WP-21](05-work-packages.md#wp-21) | Accessibility check, link check, script size, sitemap; put the website online | 6 | No finding; under 150 KB of script |
| 6.2 | Mon–Tue | [WP-22](05-work-packages.md#wp-22) | `WorkspaceFactory` and the sign-up API; email E-09 | 8 | A crash in the middle leaves no half workspace |
| 6.3 | Tue–Wed | [WP-22](05-work-packages.md#wp-22) | Pages W-13, W-14, U-17 | 8 | Home page to console in under 3 minutes, by stopwatch |
| 6.4 | Wed | [WP-23](05-work-packages.md#wp-23) | The dashboard endpoint and C-01: get-started list and numbers | 8 | Numbers equal a count by hand; under 1 second with a million log rows |
| 6.5 | Thu | [WP-23](05-work-packages.md#wp-23) | C-03, C-04, C-08; C-05 with *Renew* and email E-11 | 8 | Support can help one user from one page |
| 6.6 | Thu–Fri | [WP-24](05-work-packages.md#wp-24) | Python SDK: move MediBot's code out, together with its tests | 8 | The moved tests are green |
| 6.7 | Fri–Sat | [WP-24](05-work-packages.md#wp-24) | Make it general, synchronous and async, contract test; MediBot uses it | 8 | MediBot has no token code of its own |
| 6.8 | Sat | [WP-25](05-work-packages.md#wp-25) | TypeScript SDK: frame, discovery, check a token | 4 | Accepts ES256 only |
| 6.9 | Sat | — | **Saturday gate** (below), merge, staging, three lines in `docs/notes.md` | 2 | The gate passes |

**Saturday gate:** Someone who does not know the project creates a workspace while you only watch. Do checkpoint 2.

**Requirements finished this week:** FR-33, FR-34, FR-36, NFR-06, NFR-10.

### Week 7: Documentation, phone, profile

**15 February to 21 February** · **RED WEEK**: It needs other people and two real phones. Arrange three developers and an iPhone or Android by week 5.

**Goal:** A developer starts without your help, and a person approves on the phone.

| Task | Day | Package | What to do | Hours | Finished when |
|---|---|---|---|---|---|
| 7.1 | Mon | [WP-25](05-work-packages.md#wp-25) | TypeScript SDK: login, exchange, approval, the same contract tests | 8 | Each of the three tasks takes under 10 lines |
| 7.2 | Mon–Tue | [WP-25](05-work-packages.md#wp-25) | The sample web app | 4 | A user logs in to it |
| 7.3 | Tue | [WP-26](05-work-packages.md#wp-26) | Frame and search; DOC-01, DOC-07, DOC-08, DOC-09, DOC-12 | 6 | Every link works |
| 7.4 | Tue–Wed | [WP-26](05-work-packages.md#wp-26) | Quick starts DOC-02 to DOC-06 | 6 | Every example is run by CI |
| 7.5 | Wed | [WP-26](05-work-packages.md#wp-26) | DOC-11 from the source code. **Three developers try DOC-02; you only watch** | 4 | Each logs a user in within 30 minutes (FR-35) |
| 7.6 | Wed–Thu | [WP-27](05-work-packages.md#wp-27) | Installable web app, service worker, web push with own key per workspace | 8 | The message holds no details |
| 7.7 | Thu–Fri | [WP-27](05-work-packages.md#wp-27) | Page U-14, email E-10, real iPhone and real Android | 8 | With the page closed, the request arrives within 10 seconds |
| 7.8 | Fri–Sat | [WP-28](05-work-packages.md#wp-28) | Name in the profile, account page in tabs (U-07), name and last login on C-02 | 8 | The name reaches an app that asks for `profile` |
| 7.9 | Sat | [WP-28](05-work-packages.md#wp-28) | Download my data | 6 | A test fails when a table with a user id is missing |
| 7.10 | Sat | — | **Saturday gate** (below), merge, staging, three lines in `docs/notes.md` | 2 | The gate passes |

**Saturday gate:** Do the whole way once as Ravi: website, sign-up, quick start, agent, approval on the phone.

**Requirements finished this week:** FR-35, FR-37, FR-38, FR-39.

### Week 8: Privacy, master key, plans

**22 February to 28 February**

**Goal:** People can delete their account. The master key can be changed. Limits work.

| Task | Day | Package | What to do | Hours | Finished when |
|---|---|---|---|---|---|
| 8.1 | Mon | [WP-28](05-work-packages.md#wp-28) | Delete my account; pages U-11 and U-12 | 8 | Only the log rows we must keep remain |
| 8.2 | Mon–Tue | [WP-28](05-work-packages.md#wp-28) | Own look: name, colour with contrast check, logo | 10 | A logo with a script inside is refused |
| 8.3 | Tue–Wed | [WP-30](05-work-packages.md#wp-30) | Encrypted values carry a key number; the old format still opens | 8 | Both keys work at the same time |
| 8.4 | Wed–Thu | [WP-30](05-work-packages.md#wp-30) | The job that encrypts everything again; practise it on staging | 8 | The job reports zero left, and the old key is gone |
| 8.5 | Thu–Fri | [WP-32](05-work-packages.md#wp-32) | Migration V21, plans and limits, ADR 0013 | 8 | At the limit adding is refused, **login still works** |
| 8.6 | Fri | [WP-32](05-work-packages.md#wp-32) | The night job and page C-15 with usage | 8 | The numbers equal a count by hand from the log |
| 8.7 | Sat | [WP-34](05-work-packages.md#wp-34) | Platform admin: the guard, P-01, P-02 | 6 | A customer's owner gets 404 for every `/platform/api` address |
| 8.8 | Sat | — | Care: update libraries, small repairs, read the warnings of the month | 2 | CI green after the updates |
| 8.9 | Sat | — | **Saturday gate** (below), merge, staging, three lines in `docs/notes.md` | 2 | The gate passes |

**Saturday gate:** Change the master key on staging. Delete a person and search the whole database for their email.

**Requirements finished this week:** FR-40, FR-41, FR-42, FR-44, NFR-07.

### Week 9: Business

**1 March to 7 March** · **RED WEEK**: Four new areas in six days, and two of them (outgoing calls, moving the log table) are easy to get wrong.

**Goal:** Payment works in test mode, events reach customers, the log is kept and removed by rule.

| Task | Day | Package | What to do | Hours | Finished when |
|---|---|---|---|---|---|
| 9.1 | Mon | [WP-34](05-work-packages.md#wp-34) | Support access for one hour (P-03) | 6 | Both audit logs show each step |
| 9.2 | Mon | [WP-34](05-work-packages.md#wp-34) | P-04, P-05, a status page at another company, the support mailbox (FR-49) | 4 | The status page works while AgentPass is off |
| 9.3 | Tue | [WP-33](05-work-packages.md#wp-33) | `BillingProvider`, one provider, signed messages, ADR 0012 | 8 | False, repeated and late messages change nothing |
| 9.4 | Tue–Wed | [WP-33](05-work-packages.md#wp-33) | Buy, change, failed card, cancel and refund **in test mode**; email E-12; page W-04; the night comparison | 8 | Every step of FR-43 works in test mode |
| 9.5 | Wed–Thu | [WP-35](05-work-packages.md#wp-35) | Migration V22 and `web/OutgoingGuard` | 8 | Every address inside our own network is refused |
| 9.6 | Thu–Fri | [WP-35](05-work-packages.md#wp-35) | The sending job, C-12, DOC-10, signature check in both SDKs | 8 | A slow receiver holds nobody up |
| 9.7 | Fri | [WP-36](05-work-packages.md#wp-36) | Migration V23: the log split by month, ADR 0014. Try it with 5 million rows | 8 | The time the log was locked is written down |
| 9.8 | Sat | [WP-36](05-work-packages.md#wp-36) | Archive and drop old months; export on C-10; clean-up of unused apps (FR-57, with a moved clock) | 8 | The export opens in a spreadsheet |
| 9.9 | Sat | — | **Saturday gate** (below), merge, staging, three lines in `docs/notes.md` | 2 | The gate passes |

**Saturday gate:** Buy a plan with the provider's test card and let a payment fail: end users can still log in. Do checkpoint 3.

**Requirements finished this week:** FR-43, FR-45, FR-46, FR-47, FR-49, FR-57.

### Week 10: First security review. Social and company login

**8 March to 14 March**

**Goal:** Release 4 is complete. People log in with Google, GitHub or their company.

| Task | Day | Package | What to do | Hours | Finished when |
|---|---|---|---|---|---|
| 10.1 | Mon | [WP-37](05-work-packages.md#wp-37) | Close and restore a workspace; email E-13 (30 days with a moved clock) | 6 | Afterwards no table holds the workspace's id, except the log |
| 10.2 | Mon–Tue | [WP-31](05-work-packages.md#wp-31) | **Own security review, part 1:** crossing between workspaces, password reset, approvals, webhooks. Add `/.well-known/security.txt` | 6 | Each finding has a failing test, then a fix |
| 10.3 | Tue | [WP-40](05-work-packages.md#wp-40) | Migration V24; login with Google | 8 | `state` and `nonce` used twice are refused |
| 10.4 | Wed | [WP-40](05-work-packages.md#wp-40) | GitHub; joining to an existing account; buttons on U-01 | 8 | An unverified email never joins an account |
| 10.5 | Wed–Thu | [WP-41](05-work-packages.md#wp-41) | Prove a domain by DNS; company login with OpenID Connect | 8 | A provider's address inside our network is refused |
| 10.6 | Thu–Fri | [WP-41](05-work-packages.md#wp-41) | "Company login required", the owner's own way in, *Test* button; try two providers | 8 | An owner gets in while the provider is off |
| 10.7 | Fri–Sat | [WP-45](05-work-packages.md#wp-45) | Logout started by an app (RP-Initiated Logout), page U-18 | 8 | Someone else's `id_token_hint` is refused |
| 10.8 | Sat | [WP-45](05-work-packages.md#wp-45) | Logout sent to the apps (Back-Channel Logout) | 6 | An app that does not answer holds nothing up |
| 10.9 | Sat | — | **Saturday gate** (below), merge, staging, three lines in `docs/notes.md` | 2 | The gate passes |

**Saturday gate:** Log in with Google, GitHub and one company provider. Switch the provider off and get in as the owner.

**Requirements finished this week:** FR-18, FR-48.

### Week 11: SAML and API keys

**15 March to 21 March** · **RED WEEK**: SAML is the most dangerous part of the whole plan: mistakes in it let strangers in.

**Goal:** Large companies can connect, and scripts can work without a person.

| Task | Day | Package | What to do | Hours | Finished when |
|---|---|---|---|---|---|
| 11.1 | Mon | [WP-45](05-work-packages.md#wp-45) | Try both kinds of logout with the sample app | 2 | Logging out ends the login in the app too |
| 11.2 | Mon | [WP-42](05-work-packages.md#wp-42) | SAML with Spring Security's library: data exchange, certificates, ADR 0015 | 8 | A signed answer logs a person in |
| 11.3 | Tue | [WP-42](05-work-packages.md#wp-42) | Attack tests from the OWASP SAML cheat sheet | 10 | Changed, unsigned, repeated, old and wrapped answers are refused |
| 11.4 | Wed | [WP-42](05-work-packages.md#wp-42) | Settings on C-14; change of certificate | 6 | A certificate change locks nobody out |
| 11.5 | Wed–Thu | [WP-42](05-work-packages.md#wp-42) | Try two real providers | 8 | Both log a person in |
| 11.6 | Thu–Fri | [WP-48](05-work-packages.md#wp-48) | API keys: `ApiKeys`, `AdminGuard`, the role test again with keys | 10 | A key can never make a key or change a role |
| 11.7 | Fri | [WP-48](05-work-packages.md#wp-48) | Page C-16; a script that registers an agent | 6 | The audit log names the key |
| 11.8 | Sat | [WP-46](05-work-packages.md#wp-46) | Client ID Metadata Documents: fetch through the guard, cache | 8 | A document that names another id is refused |
| 11.9 | Sat | — | **Saturday gate** (below), merge, staging, three lines in `docs/notes.md` | 2 | The gate passes |

**Saturday gate:** Send the ten worst SAML answers by hand. None may log anybody in.

**Requirements finished this week:** FR-50, FR-53, FR-56.

### Week 12: Last functions, second review, freeze

**22 March to 28 March** · **RED WEEK**: Four packages, then the review. If time is short, the package waits, never the review.

**Goal:** Every requirement is built. On Saturday evening the code is frozen.

| Task | Day | Package | What to do | Hours | Finished when |
|---|---|---|---|---|---|
| 12.1 | Mon | [WP-46](05-work-packages.md#wp-46) | Consent page with the host name and the warning; discovery; try a current MCP app | 8 | It logs in without registering |
| 12.2 | Mon–Tue | [WP-43](05-work-packages.md#wp-43) | SCIM: the calls Entra ID and Okta really use | 8 | Creating, changing and removing a person work |
| 12.3 | Tue–Wed | [WP-43](05-work-packages.md#wp-43) | Removing ends everything; try the test tools of two providers | 8 | Tokens end at once; a team role is never touched |
| 12.4 | Wed–Thu | [WP-44](05-work-packages.md#wp-44) | Own domain: DNS check, `custom_host`, certificate | 8 | Two workspaces cannot take the same domain |
| 12.5 | Thu | [WP-44](05-work-packages.md#wp-44) | Changing over: warnings, passkeys, renewal | 8 | Existing people can still log in |
| 12.6 | Fri | [WP-47](05-work-packages.md#wp-47) | Certification: the exception for chosen apps (D-01), run `tests/conformance` | 6 | All modules pass, or each one that does not is written down |
| 12.7 | Fri–Sat | [WP-31](05-work-packages.md#wp-31) | **Own security review, part 2**, from Friday whatever is unfinished: company login, SAML, SCIM, API keys, own domain, outgoing calls. Dependency check | 10 | No known High or Critical hole |
| 12.8 | Sat | — | Care: update libraries, small repairs, read the warnings of the month | 2 | CI green after the updates |
| 12.9 | Sat | — | **Saturday gate** (below), merge, staging, three lines in `docs/notes.md` | 2 | The gate passes |

**Saturday gate:** **Code freeze.** From now on only repairs. Every row in [7.3](07-handover-plan.md#73-the-final-check-every-requirement) has finished code.

**Requirements finished this week:** FR-51, FR-52, FR-54, FR-55.

### Week 13: Prove it, document it, hand it over

**29 March to 4 April**

**Goal:** Every requirement has been tried on the final version, and the client can run it without you.

| Task | Day | Package | What to do | Hours | Finished when |
|---|---|---|---|---|---|
| 13.1 | Mon | — | Tag `v2.0.0-rc.1`, install it on an empty staging, run **all** automatic tests against it | 8 | All green |
| 13.2 | Mon–Tue | — | Try every row of [7.3](07-handover-plan.md#73-the-final-check-every-requirement) by hand | 12 | Each row has a result and a date |
| 13.3 | Wed | — | Repair what was found. A repair, its test, and that row again | 10 | No fault of class A or B is open (see [7.5](07-handover-plan.md#75-the-acceptance-session)) |
| 13.4 | Thu | — | k6 with 100 workspaces, second restore, master key change, test alarm, upgrade of a version 1 database, one `helm rollback` | 8 | Numbers and times are in `docs/acceptance.md` |
| 13.5 | Thu–Fri | — | User guide, API reference, deployment guide, runbook, threat model, limitations, release notes; new video | 8 | Someone else follows the deployment guide without asking |
| 13.6 | Fri | — | **Acceptance session with the client** ([7.5](07-handover-plan.md#75-the-acceptance-session)) | 4 | The client's list of faults, each with a class |
| 13.7 | Sat | — | Repair, run all tests again, tag `v2.0.0`, put it in production | 6 | The tag, staging and production are the same |
| 13.8 | Sat | — | **Handover:** training, access, signature ([7.6](07-handover-plan.md#76-access) to [7.8](07-handover-plan.md#78-signature)) | 4 | Signed |

**On the evening of 3 April** every requirement has been built and tried on the version in production, except the four points of
[4.1](#41-does-it-fit), which are written into the handover paper.

## 4.6 When a week does not finish

**Never work more than 60 hours to catch up, and never skip a gate.** Calculate instead. At each checkpoint (end of weeks 3, 6 and 9):

```
factor      = hours you really needed / hours planned      (only finished packages)
still to do = planned hours of everything not finished x factor
```

Example, end of week 3: the finished packages were planned with 144 hours and needed 180. The factor is 1.25. The other 636 planned hours become 795, but
only 600 are left. That is 195 hours too much, a little over three weeks. **Tell the client in the same week**, with two choices:

- **A later date.** Everything is built, and the handover moves by that many weeks. This is my advice: you want everything.
- **The same date with less.** Take away from the top of this list until it fits:

| Order | Leave out | Saves |
|---|---|---|
| 1 | Certification (WP-47, FR-55) | 6 h |
| 2 | Own domain (WP-44, FR-52) | 16 h |
| 3 | SCIM (WP-43, FR-51) | 16 h |
| 4 | Client ID Metadata Documents (WP-46, FR-54) | 16 h |
| 5 | Logout everywhere (WP-45, FR-53) | 16 h |
| 6 | API keys (WP-48, FR-56) | 16 h |
| 7 | Own look (part of WP-28, FR-40) | 10 h |

Together that is 96 hours. If you need more than that, only a later date helps.

**What is never cut:** WP-10 to WP-13, the Saturday gates, both security reviews, and week 13. Half-separated companies or an untested login are worse
than a missing function.

| If this happens | Do this |
|---|---|
| An isolation test fails, at any time | Stop everything else until it is fixed and you know why |
| WP-13 is not green on Saturday of week 3 | Do not start week 4. No second real workspace |
| A package takes twice its hours | Stop. Write down why. Cut it smaller or move it to the end |
| Something from 4.3 is missing | Do the next package that does not need it, and tell the client the same day |
| You are ill for more than three days | The date moves. Say so at once |
| The review in week 12 finds something High | It is repaired before anything else, even if the handover moves |
