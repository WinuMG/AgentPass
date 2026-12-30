# 1. What the client wants

This part is written from the client's side: what the product is, who it is for, and what must work. It says nothing about
code. How to build it is in [part 3](03-technical-design.md) and [part 5](05-work-packages.md).

## 1.1 The product in short

**AgentPass is the login and permission service for companies whose software includes AI agents.**

A company signs up on our website and gets its own address, for example `acme.agentpass.example`. Its people and customers
log in there. Its AI agents get their own identity, small tokens, and must ask a person before anything risky. Every step is
in a log that nobody can change.

> `agentpass.example` stands for the real domain, which the client still has to choose and buy (decision D-02).

**The problem it solves.** When an AI agent acts for a person today, it often gets that person's full access. The company cannot
see what the agent did, cannot stop it quickly, and the person never agreed to the one payment that went wrong.

**Why a customer would choose it.** Most login services were made for people and apps. AgentPass treats an agent as a third kind
of identity, with an owner, an end date, a list of risky actions, and live approval on a phone.

## 1.2 Who uses it

| Person | Example | What they want |
|---|---|---|
| **Founder or product owner** | Nadia, runs a clinic booking start-up | Add safe AI features without building a security system |
| **Developer** | Ravi, builds Nadia's app and agent | Log people in within an hour, with examples that work when copied |
| **Company admin** | Priya, handles staff accounts | Add and remove people, see who did what |
| **Auditor** | An outside reviewer | Read the log, change nothing |
| **End user** | Kasun, a patient | Log in easily, see what an agent may do, stop it |
| **AI agent** | MediBot | A token for exactly one job |
| **Platform operator** | You | Run the service, help customers, send bills |

The first three pay or decide to pay. Kasun never pays, but if his approval page is confusing, the product fails.

## 1.3 Where we are today

Checked in the code on 30 December 2026 (commit `a755231`).

| Area | Today | Missing for a SaaS |
|---|---|---|
| Login | Password, passkey, 6-digit code | Forgot password, recovery codes, verified email, Google or GitHub, company login |
| Apps | Full OpenID Connect, refresh tokens, self-registration | Logout across apps |
| AI agents | Owner, end date, risky actions, delegation, phone approval | Any risky action: today only a payment in LKR has checked details |
| Permissions | 8 scopes written in the code, 1 API in a settings file | Each company makes its own |
| Organisations | **One** per installation | Many, kept strictly apart |
| Admin rights | Yes or no (`is_admin`), first admin made with SQL | Roles, invitations |
| Email | **None** | Everything that needs email |
| Website | None. The bare address opens the login page | Public website, sign-up, prices, documentation |
| Developer help | API reference in Markdown | Quick starts, SDKs, a get-started page |
| Money | None | Plans, limits, usage, payment |
| Running it | Docker Compose; Helm chart never tried on a cluster | Staging, production, status page, support |
| Profile | Email only. The consent page says "See your name", but no name is stored | Name, data export, delete my account |

**What this means.** The hard security part is built and well tested. Most of the remaining work is the product around it. One
exception is separating companies from each other: that touches almost every table, so it comes first, right after recovery.

## 1.4 Scope

**In scope:** everything in the tables of section 1.6.

**Out of scope for all releases in this guide:**

- Native iPhone and Android apps. The approval page becomes an installable web app instead (FR-39).
- Holding or moving money for customers. AgentPass approves a payment; it never makes one.
- A real medical product. MediBot stays a demo with made-up data.
- Checking who a person really is (passport, ID card).
- Several regions, and a separate database per customer.

## 1.5 Releases

The product is **handed over once, on 3 April 2027**. The releases are steps on the way there. Each has a tag, so there is always a working version to
go back to.

| Release | Name | A customer can now... | Built in |
|---|---|---|---|
| **1.0** | Core | Install AgentPass for one organisation | Week 1 |
| **1.1** | Recovery | Get back in without calling an admin | Week 1 |
| **2** | Workspaces | Share one AgentPass with other companies, each seeing only its own data | Weeks 1 to 5 |
| **3** | Self-service | Find us, sign up, connect an app, all without talking to us | Weeks 3 to 8 |
| **4** | Business | Pay, and rely on it | Weeks 8 to 10 |
| **5** | Enterprise | Use their own company login and domain | Weeks 10 to 12 |
| | **Final check and handover** | | **Week 13, 3 April 2027** |

**About the time.** 13 weeks of 60 hours are 780 hours, and the plan needs all of them. If the packages take their longest, 2.7 weeks are missing. The numbers
and what to do then are in [part 4](04-release-plan.md#41-does-it-fit).

**About selling.** At the handover, payment works in test mode only, the legal pages are drafts, and no outside expert has tested the security. So the first
users are invited testers: three to five friendly companies, free of charge. See [7.4](07-handover-plan.md#74-what-stays-open-on-the-last-day).

## 1.6 Requirements

The numbers continue those of the first project (FR-01 to FR-18). **Must** means the release cannot go out without it. **Should**
means it is planned but may slip. **Could** is the first to be cut. "Accepted when" is how the client checks it.

### Release 1.1: recovery

| ID | Requirement | Priority | Accepted when |
|---|---|---|---|
| **FR-19** | **Email that arrives.** AgentPass sends email through any SMTP service and tries again when it fails | Must | The mail service is stopped, someone asks for a reset link, the service starts again, and the email arrives. No email is lost when the server restarts |
| **FR-20** | **Forgot password.** A person sets a new password through a link in an email | Must | The link works once and for 30 minutes. A known and an unknown email get the same answer on the page. All other logins of that person end. 2-step login is still asked afterwards |
| **FR-21** | **Verified email.** A person proves the address is theirs | Must | After the click, the account page, the console and `/userinfo` say verified. A link for an old address does nothing |
| **FR-22** | **Recovery codes.** Someone who lost their phone still gets in | Must | Turning on 2-step login shows 10 codes once. Each works once. New codes cancel the old ones |
| **FR-23** | **Change password.** From the account page, with the current one | Should | A wrong current password is refused and counts as a failed login. Other browsers are logged out |
| **FR-24** | **Security notices.** An email when something important changes | Should | An email arrives for: password changed, passkey added or removed, 2-step login turned on or off, recovery code used |

### Release 2: workspaces

| ID | Requirement | Priority | Accepted when |
|---|---|---|---|
| **FR-25** | **Separate workspaces.** Each company has its own address, users, apps, agents, permissions, keys and log | Must | An admin of Acme cannot see, change or guess anything of Beta, by page, API or token. The same email can have an account in both |
| **FR-26** | **Roles.** Owner, admin, developer, support, auditor | Must | Every console action is tried with every role; each is allowed or refused exactly as the table in [3.6](03-technical-design.md#36-roles) says |
| **FR-27** | **Invitations.** An owner or admin invites someone by email, with a role | Must | The link works once, for 7 days, only for that address. It can be withdrawn. Nobody can invite someone to a higher role than their own |
| **FR-28** | **Own APIs and permissions.** A company creates its APIs and scopes in the console | Must | A new scope appears on the consent page without a new release. A scope in use cannot be deleted by accident |
| **FR-29** | **Own risky actions.** A company describes what a person approves, for example "Send contract {number} to {name}" | Must | The person sees exactly those values, the token carries them, and the API can refuse anything else. Payments still work as before |
| **FR-30** | **Signing keys page** in the console | Should | An owner can rotate and remove a key without the command line |
| **FR-31** | **Upgrade without loss.** A version 1 installation becomes the first workspace | Must | A copy of a version 1 database is upgraded: old passwords, passkeys, tokens, apps and log rows all still work |
| **FR-32** | **Sign-up rules.** Each workspace chooses: open, invited people only, or closed | Should | In a closed workspace the sign-up page says so. Sign-up no longer reveals whether an email already has an account |

### Release 3: self-service

| ID | Requirement | Priority | Accepted when |
|---|---|---|---|
| **FR-33** | **Public website.** What it is, how it works, prices, security, contact, legal pages | Must | Every page in [2.2](02-web-pages.md#22-public-website) exists, works on a phone, and shows its text with JavaScript off |
| **FR-34** | **Company sign-up.** From the website to a working workspace | Must | A stranger gets from the home page to their own console in under 3 minutes without help |
| **FR-35** | **Get started.** A checklist that leads to the first login | Must | A developer who has never seen AgentPass logs a user in to a sample app within 30 minutes. Test it with three real people |
| **FR-36** | **Dashboard.** The console opens with what matters today | Should | Shows active users, agents, waiting problems and recent events; every number leads to its list |
| **FR-37** | **Developer documentation** on the website | Must | Every code example is run by an automatic test |
| **FR-38** | **SDKs** for Python and TypeScript | Must | Checking a token, exchanging it, and asking for an approval each take under 10 lines |
| **FR-39** | **Approvals on the phone.** Install the approval page and get a push message | Should | With the page closed, a request appears on the phone within 10 seconds. The message never shows the details |
| **FR-40** | **Own look.** Logo, colour and name on the login pages | Should | A colour that makes text unreadable is refused |
| **FR-41** | **Profile and privacy.** Name, download my data, delete my account | Must | The name reaches apps that ask for `profile`. The download holds everything about the person. After deleting, only the log rows we must keep remain |

### Release 4: business

| ID | Requirement | Priority | Accepted when |
|---|---|---|---|
| **FR-42** | **Plans and limits** | Must | A workspace at its limit gets a clear message when it adds something. **End users can always log in**, whatever the bill says |
| **FR-43** | **Payment by card**, monthly or yearly | Must | Buy, change plan, failed card and cancel all work in the provider's test mode. We never see a card number |
| **FR-44** | **Usage page** | Must | The numbers equal a count made by hand from the log |
| **FR-45** | **Platform admin.** The operator sees all workspaces | Must | Can find, suspend and restore a workspace. **Cannot** see its users unless the owner allows it, and then it is logged |
| **FR-46** | **Webhooks.** AgentPass tells the customer's system about events | Should | Signed, tried again on failure, never sent to an address inside our own network |
| **FR-47** | **Log retention and export** | Must | Rows older than the agreed time are archived, then removed. An export opens in a spreadsheet |
| **FR-48** | **Close a workspace** | Must | The owner downloads everything and closes it. After 30 days it is gone, and can be restored until then |
| **FR-49** | **Help and status.** Support address and a public status page | Should | The status page still works when AgentPass is down |
| **FR-57** | **Clean-up** of self-registered apps nobody uses | Could | An app without a login for 90 days is removed, and logged |

### Release 5: enterprise

| ID | Requirement | Priority | Accepted when |
|---|---|---|---|
| **FR-18** | **Google and GitHub login** (left over from version 1) | Should | An account is never joined to another one on an unverified email |
| **FR-50** | **Company login (SSO)** with OpenID Connect and SAML | Must | Works with two different real providers. An owner can still get in when the company login is broken |
| **FR-51** | **Automatic staff list (SCIM)** | Could | Someone removed in the company's system is out of AgentPass within minutes |
| **FR-52** | **Own domain**, such as `login.acme.com` | Could | The certificate is made and renewed automatically |
| **FR-53** | **Logout everywhere** | Should | Logging out of AgentPass also ends the login in apps that support it |
| **FR-54** | **Client ID Metadata Documents** for MCP apps | Should | An MCP app logs in with a web address as its id, without registering |
| **FR-55** | **OpenID certification** | Could | All modules pass; needs decision D-01 |
| **FR-56** | **API keys for automation** | Should | A script can register an agent. The key has a role, an end date, and can be removed |

## 1.7 Quality targets

| ID | Target | How it is measured |
|---|---|---|
| **NFR-01** | **Separation.** No data ever crosses from one workspace to another | Every endpoint is tried with another workspace's ids and tokens, on every build |
| **NFR-02** | **Speed.** On the production servers, `/token` at 500 requests a second: 99 of 100 answered within 100 ms | k6 against staging. This replaces the version 1 target, which a laptop missed (164 ms at about 3,000 a second) |
| **NFR-03** | **Available** 99.9% of each month (at most about 43 minutes down) | Checked from outside every minute |
| **NFR-04** | **Recovery.** At most 5 minutes of data lost, back within 1 hour | Restore practised every three months |
| **NFR-05** | **Security.** No known High or Critical hole; an outside test before the first paying customer | CI, and the tester's report |
| **NFR-06** | **Usable by everyone.** WCAG 2.2 level AA, keyboard only, screen reader, from 360 pixels wide | Automatic check plus one manual pass per release |
| **NFR-07** | **Privacy.** Only needed data, a reason and a keeping time for each item, export and deletion | The table in [3.11](03-technical-design.md#311-privacy) |
| **NFR-08** | **Easy to watch.** Alarms reach a person within 5 minutes | A test alarm every month |
| **NFR-09** | **Easy to change.** Server coverage stays at 90% or more; every change goes through CI | CI |
| **NFR-10** | **Ready for other languages.** English first, texts kept in one place | A second language needs no change in the page code |

## 1.8 How we know it works as a business

Look at these every month from the first invited testers on. The targets are a starting proposal for the client to change.

| Measure | First target |
|---|---|
| New workspaces that log in a first user within 7 days | 40% |
| Time from sign-up to that first login | Under 30 minutes for half of them |
| Workspaces with at least one AI agent | 25%. This is what makes us different |
| Approval requests answered before they expire | 80% |
| Beta companies that would be "very disappointed" to lose it | 4 out of 10 |
