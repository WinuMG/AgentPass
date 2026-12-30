# AgentPass: from the core to the full product

**Requirements and build guide.** Version 1, 30 December 2026, for the code at commit `a755231`.

## In one page

**Where we are.** AgentPass logs people in, gives AI agents their own identity and asks a person before anything risky. That core is
finished and well tested. It serves one organisation.

**Where we want to go.** A service on the web: a company signs up, gets its own workspace, connects its apps and agents, and pays by the
month.

**What is missing.** Email and account recovery, separate companies, roles and invitations, own permissions, a public website, developer
documentation and SDKs, billing, and running it for real.

**The plan.** 13 weeks from 4 January to 4 April 2027, 60 hours a week, one person with AI, **one handover on Saturday 3 April**. All 44 work packages and all
67 requirements are in it.

| Weeks | Content |
|---|---|
| 1 | Close version 1, email and recovery |
| 1 to 3 | Separate the companies, roles, staging |
| 4 to 5 | Own permissions and actions, production, website |
| 6 to 8 | Sign-up, SDKs, documentation, phone, privacy |
| 8 to 10 | Plans, payment in test mode, webhooks, operation |
| 10 to 12 | Google, GitHub and company login, SAML, SCIM, API keys, own domain |
| 13 | Try everything, documents, handover |

**Honest limits.** The plan has no spare hour. If the packages take their longest, 2.7 weeks are missing. Without a payment account, a lawyer and an outside
security test, the product is complete at the handover but **must not be sold yet**.

**The three most important rules**

1. Separate the companies first and completely. No second real company before the end of week 3.
2. Never skip a Saturday gate. If time is short, a function waits, not a test.
3. No paying customer before an outside security test.

## Read this

| Part | Content | For |
|---|---|---|
| [1. What the client wants](01-requirements.md) | Product, customers, scope, requirements FR-19 to FR-57 | Client, you |
| [2. Every web page](02-web-pages.md) | Website, user pages, console, documentation, emails | Client, you |
| [3. How to build it](03-technical-design.md) | Architecture, decisions, database, API, security, hosting | You |
| [4. The plan](04-release-plan.md) | 13 weeks, task by task, with days, hours and gates | Client, you |
| [5. Work packages](05-work-packages.md) | Each task with files, tests and a prompt for your AI tool | You |
| [6. Quality, risks and decisions](06-acceptance-and-risks.md) | Checklists, risks, questions for the client, words | Client, you |
| [7. The handover plan](07-handover-plan.md) | Final check of every requirement, access, training, signature | Client, you |

**First, do this:** read this page and [4.1](04-release-plan.md#41-does-it-fit). Send the client [6.3](06-acceptance-and-risks.md#63-decisions-for-the-client) and
[7.4](07-handover-plan.md#74-what-stays-open-on-the-last-day) today, because their answers take time. On 4 January start with task 1.1 in
[4.5](04-release-plan.md#45-week-by-week-task-by-task).

## How far to trust it

- What is said about today's code was checked in the code. The database changes were run on PostgreSQL 16 after the existing ones.
- Everything marked *new* is a design. Expect to change some of it while building, and then change the guide too.
- The hours are estimates from the pace of version 1. After week 3 you know how good they are.
- Laws, payment providers and prices change. They were looked up on 30 December 2026 by web search; ask again before you decide.
