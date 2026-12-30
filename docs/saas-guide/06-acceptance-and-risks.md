# 6. Quality, risks and decisions

## 6.1 When is something finished?

**A work package** is finished when all of these are true:

- [ ] The "accepted when" of its requirement was tried **by hand**, not only by tests.
- [ ] Tests show that it works, that it refuses, and the odd cases (twice, at once, too late, someone else's).
- [ ] All existing tests pass. None was weakened; each changed one is explained.
- [ ] From release 2: the isolation test and the role test cover every new endpoint.
- [ ] Every security change writes an audit event. No secret or personal data in the log.
- [ ] New pages have all five states ([2.1](02-web-pages.md#21-rules-for-every-page)) and work with the keyboard and at 360 pixels.
- [ ] The migration only adds, and the last version still runs on it.
- [ ] `threat-model.md`, `api-reference.md`, `user-guide.md` and `known-limitations.md` are up to date, where touched.
- [ ] CI is green. You can explain each changed file in one sentence.

**The handover** also needs: a day on staging without an alarm, the upgrade tried on a copy of real data, the way back tried once, release notes
written, and `docs/acceptance.md` filled in.

## 6.2 Risks

| # | Risk | Chance | Harm | What we do | Sign that it is happening |
|---|---|---|---|---|---|
| R-1 | One company sees another's data | Low | **Ends the business** | Three locks, isolation test, outside test, no second real workspace before WP-13 | Any failing isolation test: stop everything |
| R-2 | 13 weeks are not enough: the plan has no spare hour | **High** | High | Checkpoints after weeks 3, 6 and 9; calculate and tell the client in the same week ([4.6](04-release-plan.md#46-when-a-week-does-not-finish)) | The factor is above 1.1 |
| R-3 | One person does everything | High | High | Written guide, runbook, everything in git, a second person with access to domain, hosting and the master key | You cannot take a week off |
| R-4 | AI writes security code you do not understand | High | High | Small packages, tests first, read before commit, outside test | You merge because "the tests are green" |
| R-5 | 60 hours a week for 13 weeks: mistakes from tiredness | **High** | High | Sundays free, never more hours to catch up, gates every Saturday | You merge without reading |
| R-6 | Nobody wants it | Medium | High | No beta fits into the 13 weeks. Show it to 3 friendly companies from week 8, test with 3 to 5 after the handover | Workspaces without a first login |
| R-7 | The Helm chart does not work on a real cluster | Medium | Medium | Try it in week 3, not in week 5 | Login does not work on k3d |
| R-8 | The payment provider refuses the company | Medium | Medium | One interface; test mode is enough for the handover. Ask early (D-05) | |
| R-9 | Emails land in spam | Medium | Medium | SPF, DKIM, DMARC; watch failures; passkeys need no email | People ask for the link twice |
| R-10 | The log's next month is missing, so nobody can log in | Low | High | Two months ahead, alarm | The alarm |
| R-11 | The master key is lost or leaked | Low | High | Secret manager, two people, WP-30 | |
| R-12 | Work grows without end | High | Medium | Nothing new enters the 13 weeks. The order for leaving out is in 4.6 | A package takes twice its size |

## 6.3 Decisions for the client

Ask for these early. Each blocks something.

| # | Question | My advice | Needed before |
|---|---|---|---|
| **D-01** | Loosen the nonce rule so OpenID certification is possible (FA-40)? | Only as an exception for chosen apps, off by default | 19 March, WP-47 |
| **D-02** | Name and domain? "AgentPass" may already be in use | Search for trademarks and domains first. The issuer is written into every token, so changing it later hurts | **5 January**, WP-20 |
| **D-03** | Where is it hosted, in which country, who pays? | One provider with managed PostgreSQL, Redis and Kubernetes, near the first customers | **5 January**, WP-20 |
| **D-04** | Prices and limits | Start with the table in 3.9. Free during the beta | 29 January, WP-32 |
| **D-05** | In which country is the company registered, and which payment provider? | See 3.9; ask two of them now, answers take time. **Today: no account, so test mode only** | Test account: 5 January. Real one: before selling |
| **D-06** | Who checks the legal texts and the data protection duties? | A local lawyer, before the first real customer. Part of the law is reported to start on 1 January 2027. **Today: no lawyer, so the pages stay DRAFT** | Open sign-up in production |
| **D-07** | Money for an outside security test? | Yes. Without it, do not take paying customers. **Today: no money for it** | First paying customer |
| **D-08** | How long is the audit log kept? | 13 months | 29 January, WP-36 |
| **D-09** | How is it delivered? | Production on Kubernetes with the Helm chart. Docker Compose stays for one organisation and for developers | Week 5 |
| **D-10** | Who is the second person with access? | Name one before production | **5 January**, WP-20 |

## 6.4 Checklist before the first paying customer

- [ ] Releases 2 and 3 finished; 3 or more beta companies used it for a month
- [ ] Outside security test, nothing High or Critical open
- [ ] Restore practised in the last month, with the time written down
- [ ] Alarms reach a person, also at night
- [ ] Master key in a secret manager, two people can reach it, change practised
- [ ] Terms, privacy and data processing agreement checked by a lawyer
- [ ] Status page and support address answered within a day
- [ ] Payment, failed payment, cancel and refund tried with a real card
- [ ] Everything the website promises is true today

## 6.5 Words

| Word | Meaning |
|---|---|
| **Workspace** | One company's own part of AgentPass, with its own address, users, keys and log. Others say "tenant" |
| **Issuer** | The address written into every token: who made it |
| **Scope** | One permission, for example `appointments:book` |
| **Risky scope** | A permission the person must approve each time |
| **Action type** | What a person approves: a sentence with exact values |
| **Delegation** | An agent acts for a person, with a token that names both |
| **CIBA** | The standard for "ask the person on their phone" |
| **MCP** | A standard way for AI agents to call tools |
| **Outbox** | A table of emails still to be sent |
| **Row-level security** | PostgreSQL itself hides rows that do not belong to you |
| **Migration** | A file that changes the database, run once |
| **Webhook** | We call the customer's address when something happens |
| **SSO, SAML** | People log in with their company's account |
| **SCIM** | The company's staff list is copied automatically |
| **SDK** | A ready-made package for developers |
| **Seller of record** | A payment company that sells in its own name and handles sales tax |
| **Staging** | A copy of production where we try things first |
| **Runbook** | What to do when an alarm goes off |
