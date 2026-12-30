# 7. The handover plan

The product is handed over once, on **Saturday 3 April 2027**. This part says what is handed over, how it is proved, who gets which key, and what
is still open. The work before it is in [part 4](04-release-plan.md).

**One rule:** nobody signs for something they have not seen working. That is why the acceptance session is on Friday and the signature on Saturday.

## 7.1 The last week

| Day | What | Who | Result |
|---|---|---|---|
| Mon 29 March | Final version on an empty staging, all automatic tests | You | `v2.0.0-rc.1`, all green |
| Mon to Tue | Every row of 7.3 by hand | You, and one person who did not build it | A filled table |
| Wed 31 March | Repair | You | No fault of class A or B |
| Thu 1 April | Speed, restore, master key, alarm, upgrade, way back | You | Numbers in `docs/acceptance.md` |
| Thu to Fri | Documents and video | You | Section 7.2 complete |
| Fri 2 April | **Acceptance session**, 2 hours | Client and you | A list of faults with classes |
| Fri to Sat | Last repairs, `v2.0.0` into production | You | The tag, staging and production are the same |
| Sat 3 April | **Training, access, signature** | Client, second person, you | Signed |
| Sun 4 April | Reserve | | |

Nothing new is built in this week. An idea goes on a list for later.

## 7.2 What the client gets

| | Item | Where |
|---|---|---|
| ☐ | Source code, tag `v2.0.0`, green CI | GitHub |
| ☐ | Production and staging, running | `*.agentpass.example`, `*.staging.agentpass.example` |
| ☐ | Public website and developer documentation | `www.agentpass.example` |
| ☐ | Python and TypeScript SDK, with a sample app | `sdks/` |
| ☐ | MediBot demo and the demo workspace | `medibot/`, W-06 |
| ☐ | Filled acceptance list with proof | `docs/acceptance.md`, made from 7.3 |
| ☐ | User guide, API reference, deployment guide | `docs/` |
| ☐ | Runbook: each alarm, restore, key change, emergency steps | `docs/runbook.md` |
| ☐ | Threat model, notes of both security reviews, decision records 0006 to 0015 | `docs/threat-model.md`, `docs/adr` |
| ☐ | Results: speed, restore, conformance, accessibility | `tests/k6/RESULTS.md`, `docs/acceptance.md`, `tests/conformance` |
| ☐ | What it does not do | `docs/known-limitations.md`, and 7.4 |
| ☐ | Monthly costs and the date each contract ends | One page, given in person |
| ☐ | Video of 3 minutes | Link in `README.md` and on W-06 |
| ☐ | List of all access (7.6) | Password manager, **never in git or email** |

## 7.3 The final check: every requirement

Every requirement of the project is here, FR-01 to FR-57 and NFR-01 to NFR-10. A script compared this table with part 1 and part 5: none is missing. Try each
row on the final version and write into "Result": ✅ works, ❌ with a fault number, or ⚠️ open with the reason.
The exact rule for each one is "accepted when" in [1.6](01-requirements.md#16-requirements).

### Version 1: must still work

| Requirement | Package | Built in week | How you try it in week 13 | Result |
|---|---|---|---|---|
| **FR-01** Sign up and log in with email and password | v1 | Done | Sign up, log out, log in with email and password | ☐ |
| **FR-02** Authorization Code flow with PKCE | v1 | Done | Log in to the sample app; repeat with a wrong PKCE value: refused | ☐ |
| **FR-03** Signed access, ID and refresh tokens | v1 | Done | Look at the three tokens of that login; a changed token is refused | ☐ |
| **FR-04** JWKS and discovery | v1 | Done | Open discovery and `jwks.json` of two workspaces | ☐ |
| **FR-05** Refresh token rotation and reuse detection | v1 | Done | Use a refresh token twice: the whole family ends | ☐ |
| **FR-06** Client Credentials | v1 | Done | An agent gets its own token with its secret | ☐ |
| **FR-07** Passkeys | v1 | Done | Add a passkey and log in with it | ☐ |
| **FR-08** 2-step login | v1 | Done | Turn on 2-step login and log in with the code | ☐ |
| **FR-09** Admin console | v1 | Done | Open every console page as an owner | ☐ |
| **FR-10** Agents with owner, scopes and end date | v1 | Done | Register an agent; one past its end date gets no token | ☐ |
| **FR-11** Consent for agents, revocable | v1 | Done | Allow an agent, then take it back: its next call is refused | ☐ |
| **FR-12** Token Exchange | v1 | Done | MediBot books an appointment for Kasun; the token names both | ☐ |
| **FR-13** Approval of risky actions (CIBA) | v1 | Done | MediBot asks for a payment; approve once, deny once, let one expire | ☐ |
| **FR-14** MCP authorization | v1 | Done | An MCP app registers and calls a tool | ☐ |
| **FR-15** Audit log | v1 | Done | Find all steps above in the audit log; try to change a row in SQL: refused | ☐ |
| **FR-16** Revoke and introspect | v1 | Done | Revoke a token; `/introspect` says inactive | ☐ |
| **FR-17** Signing key rotation | v1 | Done | Rotate the key; old tokens work until they end | ☐ |

### Recovery

| Requirement | Package | Built in week | How you try it in week 13 | Result |
|---|---|---|---|---|
| **FR-19** Email that arrives | WP-04 | 1 | Mail server off, ask for a link, server restart, mail server on: it arrives | ☐ |
| **FR-20** Forgot password | WP-05 | 1 | Reset; use the link again: refused; the other browser is logged out; 2-step login is asked | ☐ |
| **FR-21** Verified email | WP-06 | 1 | Click the link; account page, console and `/userinfo` say verified | ☐ |
| **FR-22** Recovery codes | WP-07 | 1 | Log in with a recovery code; use it again: refused | ☐ |
| **FR-23** Change password | WP-08 | 1 | Wrong current password: refused; right one: the other browser is out | ☐ |
| **FR-24** Security notices | WP-08 | 1 | Five changes, five emails | ☐ |

### Workspaces

| Requirement | Package | Built in week | How you try it in week 13 | Result |
|---|---|---|---|---|
| **FR-25** Separate workspaces | WP-10, WP-11, WP-12, WP-13 | 3 | As Acme's owner, try Beta by page, API and token; isolation test green | ☐ |
| **FR-26** Roles | WP-14 | 3 | Log in with each of the five roles; role test green | ☐ |
| **FR-27** Invitations | WP-15 | 4 | Invite, accept, use again, withdraw, invite to a higher role | ☐ |
| **FR-28** Own APIs and permissions | WP-16 | 4 | Make a scope; see it on the consent page; delete it while in use: refused | ☐ |
| **FR-29** Own risky actions | WP-17 | 4 | Approve "Send contract"; change the number: the API refuses | ☐ |
| **FR-30** Signing keys page | WP-18 | 5 | Rotate and remove a key by clicking | ☐ |
| **FR-31** Upgrade without loss | WP-10 | 1 | Upgrade a copy of a version 1 database; log in with an old password and passkey | ☐ |
| **FR-32** Sign-up rules | WP-15 | 4 | Try the three rules; a known email looks like an unknown one | ☐ |

### Self-service

| Requirement | Package | Built in week | How you try it in week 13 | Result |
|---|---|---|---|---|
| **FR-33** Public website | WP-21 | 6 | Open W-01 to W-15 on a phone, and with JavaScript off | ☐ |
| **FR-34** Company sign-up | WP-22 | 6 | A stranger, a stopwatch, under 3 minutes | ☐ |
| **FR-35** Get started | WP-23 | 7 | The notes of the three developers from week 7; repeat with one new person | ☐ |
| **FR-36** Dashboard | WP-23 | 6 | Compare the numbers with a count by hand; click each one | ☐ |
| **FR-37** Developer documentation | WP-26 | 7 | The documentation test is green; follow DOC-02 once by hand | ☐ |
| **FR-38** SDKs | WP-24, WP-25 | 7 | Count the lines of the three tasks in Python and TypeScript | ☐ |
| **FR-39** Approvals on the phone | WP-27 | 7 | Page closed, iPhone and Android: within 10 seconds, without details | ☐ |
| **FR-40** Own look | WP-28 | 8 | Set a logo and a colour; try light yellow on white: refused | ☐ |
| **FR-41** Profile and privacy | WP-28 | 8 | Download, delete, then search the database for the email | ☐ |

### Business

| Requirement | Package | Built in week | How you try it in week 13 | Result |
|---|---|---|---|---|
| **FR-42** Plans and limits | WP-32 | 8 | Go over a limit: clear message, and the end user still logs in | ☐ |
| **FR-43** Payment by card | WP-33 | 9 | **Test mode:** buy, change, failed card, cancel | ☐ |
| **FR-44** Usage page | WP-32 | 8 | Compare with a count by hand | ☐ |
| **FR-45** Platform admin | WP-34 | 9 | Suspend and restore; ask for support access; look at both logs | ☐ |
| **FR-46** Webhooks | WP-35 | 9 | Receive an event, check the signature; send one to `127.0.0.1`: refused | ☐ |
| **FR-47** Log retention and export | WP-36 | 9 | Archive an old month on staging; open the export in a spreadsheet | ☐ |
| **FR-48** Close a workspace | WP-37 | 10 | Close, restore, close; move the clock 30 days | ☐ |
| **FR-49** Help and status | WP-34 | 9 | Stop staging: the status page still answers. Write to support | ☐ |
| **FR-57** Clean-up | WP-36 | 9 | An app unused for 90 days (moved clock) is gone, with a log row | ☐ |

### Enterprise

| Requirement | Package | Built in week | How you try it in week 13 | Result |
|---|---|---|---|---|
| **FR-18** Google and GitHub login | WP-40 | 10 | Log in with Google and with GitHub; an unverified email joins nothing | ☐ |
| **FR-50** Company login (SSO) | WP-41, WP-42 | 11 | Two providers with OpenID Connect, two with SAML; the owner's way in | ☐ |
| **FR-51** Automatic staff list (SCIM) | WP-43 | 12 | Remove a person at the provider; their token ends within minutes | ☐ |
| **FR-52** Own domain | WP-44 | 12 | Connect a test domain; look at the certificate | ☐ |
| **FR-53** Logout everywhere | WP-45 | 11 | Log out of AgentPass; the sample app is logged out too | ☐ |
| **FR-54** Client ID Metadata Documents | WP-46 | 12 | An MCP app logs in with a web address as its id | ☐ |
| **FR-55** OpenID certification | WP-47 | 12 | The results of `tests/conformance` for the certification profile | ☐ |
| **FR-56** API keys for automation | WP-48 | 11 | A script registers an agent; an expired key is refused | ☐ |

### Quality targets

| Requirement | Package | Built in week | How you try it in week 13 | Result |
|---|---|---|---|---|
| **NFR-01** Separation | WP-13 | 3 | Isolation test green as the ordinary database user | ☐ |
| **NFR-02** Speed | WP-20 | 5 | k6 on staging: 500 a second, 99 of 100 within 100 ms | ☐ |
| **NFR-03** Available | WP-20 | 5 | Report of the outside check from week 5 on | ☐ |
| **NFR-04** Recovery | WP-20 | 5 | Two restores, with data loss and time | ☐ |
| **NFR-05** Security | WP-30, WP-31 | 12 | Both own reviews; **outside test: open** | ☐ |
| **NFR-06** Usable by everyone | WP-21 | 6 | Automatic scan of all pages; one pass with keyboard and screen reader | ☐ |
| **NFR-07** Privacy | WP-28 | 8 | Go through the table in 3.11, row by row | ☐ |
| **NFR-08** Easy to watch | WP-20 | 5 | Test alarm: on the phone within 5 minutes | ☐ |
| **NFR-09** Easy to change | WP-01 | 1 | CI: green, server coverage 90% or more | ☐ |
| **NFR-10** Ready for other languages | WP-21 | 6 | Add a second language file for one page: no page code changes | ☐ |

### Open points from version 1

| Requirement | Package | Built in week | How you try it in week 13 | Result |
|---|---|---|---|---|
| **FA-18** CI on GitHub | WP-01 | 1 | Green on the final tag | ☐ |
| **FA-29** `orjson` in MediBot | WP-01 | 1 | Updated, or accepted in writing | ☐ |
| **FA-31** Speed of `/token` | WP-20 | 5 | Replaced by NFR-02, measured on staging | ☐ |
| **FA-38** Full Redis gives 500 | WP-03 | 1 | 503 with `Retry-After` | ☐ |
| **FA-40** Nonce rule and certification | WP-47 | 12 | Exception for chosen apps, off by default | ☐ |

## 7.4 What stays open on the last day

Send this list in **week 1**, not in week 13. It is part of the signature.

| Open | Why | What is not allowed until then | Who closes it |
|---|---|---|---|
| Outside security test (NFR-05, D-07) | No money for it now | Paying customers | Client: order a tester. Then WP-31, second half |
| Real payment (FR-43, D-05) | No account at a provider | Selling | Client: company papers and account. Then one real purchase and one real refund |
| Terms, privacy, data processing (W-10 to W-12, D-06) | No lawyer | Open sign-up in production. Invited testers only, and tell them it is a test | Client: a lawyer |
| 99.9% available (NFR-03) | Needs months | Promising it in a contract | Whoever runs it: read the report each month |
| Sending in the certification results (FR-55) | Check the fee and the conditions first | Calling it "certified" | Client |
| SDKs in the public package directories | The name is the client's decision | — | Client chooses, then publish |
| No real company has used it for a month | No time for a beta in 13 weeks | Calling it "proven" | Client: 3 to 5 friendly companies first |

The list for the day of the first paying customer is in [6.4](06-acceptance-and-risks.md#64-checklist-before-the-first-paying-customer).

## 7.5 The acceptance session

Friday 2 April, 2 hours, on staging. **The client clicks, you sit beside them.**

| Minutes | What the client does | Proves |
|---|---|---|
| 0 to 10 | Opens the website on a phone, creates a workspace | FR-33, FR-34 |
| 10 to 25 | Invites a colleague as Developer, makes an app and an agent | FR-26, FR-27, FR-35 |
| 25 to 40 | Makes a permission and an action, approves it on the phone | FR-28, FR-29, FR-39 |
| 40 to 50 | Forgets the password, gets back in; loses the phone, uses a recovery code | FR-20, FR-22 |
| 50 to 65 | Tries to open the data of a second workspace | FR-25, NFR-01 |
| 65 to 75 | Logs in with a company account | FR-50 |
| 75 to 90 | Buys a plan with a test card, looks at usage, gets a webhook | FR-43, FR-44, FR-46 |
| 90 to 100 | Finds everything in the audit log and exports it | FR-15, FR-47 |
| 100 to 110 | Suspends and restores a workspace as the operator | FR-45 |
| 110 to 120 | Goes through 7.3 and 7.4, writes down faults | All |

**Faults get a class. Agree on it before the session.**

| Class | Meaning | Handover? |
|---|---|---|
| **A** | Data of another company is visible, login does not work, or data is lost | No. The date moves |
| **B** | A "Must" requirement does not work and there is no way around it | No, until it is repaired |
| **C** | It works, but with a mistake or a detour | Yes, with a date for the repair |
| **D** | A wish | Yes. It goes on the list for later |

## 7.6 Access

First add the new owner, then test that **they** can get in, then remove yourself or lower your rights. Never the other way round.

| Access | Hand over | Then |
|---|---|---|
| Domain and DNS | Move the account to the client, two people with 2-step login | Check the renewal date and the card |
| Hosting: servers, PostgreSQL, Redis, storage | Client becomes owner | New database passwords |
| GitHub | Client becomes owner of the repository | Look at who else has access; replace all CI secrets |
| **Master key** | In the secret manager, two people can read it. In person, never by chat or email | Change it once together, with the runbook (WP-30). This is also the training |
| Operator workspace of AgentPass | Client gets the role owner, with a passkey and recovery codes | They log in once and use P-01 |
| Email sending | Account and DNS records (SPF, DKIM, DMARC) | Send one test email |
| Payment provider | Test account | Later the client opens the real one |
| Google and GitHub login apps | Move them to accounts of the client | New secrets |
| Alarms, status page, support mailbox | Phone numbers of the client | A test alarm reaches them |

At the end, the client signs in to each one alone. A row is finished only then.

## 7.7 Training

Three short sessions on 3 April. People do it themselves; talking does not count. Record the screen, without secrets.

| Session | For | They do it themselves | Length |
|---|---|---|---|
| **Company admin** | Whoever helps customers | Invite someone, change a role, help a locked-out user, read the log | 45 min |
| **Operator** | The second person (D-10) | Follow one alarm in the runbook, restore a copy on staging, install an update and take it back, change the master key | 90 min |
| **Developer** | Whoever continues the code | Start it from a fresh clone, run the tests, read `docs/development-rules.md`, make one small change with a pull request | 45 min |

**Test of the handover:** the second person starts everything from the documents while you say nothing. Each question they must ask is a gap in the
documents. Close it the same day.

## 7.8 Signature

Copy this page, fill it in, and keep it with the contract.

```
Handover of AgentPass, version v2.0.0, commit ____________, on ____ April 2027

[ ] The items in 7.2 were received.
[ ] The check in 7.3 was seen.   Works: ____ of 67    Open: ____    Faults class C: ____
[ ] The open points in 7.4 are known. In particular:
      no paying customers before an outside security test,
      no open sign-up before a lawyer has checked the legal pages,
      payment works in test mode only.
[ ] Access was moved and tried (7.6).
[ ] Training was held (7.7).

Faults of class C and the date of repair: ______________________________________

Client: ______________________        Builder: ______________________
```

## 7.9 After the handover

A proposal; agree on it before week 13.

| When | What |
|---|---|
| **First 2 weeks** (to 17 April) | You look at alarms and logs every day. Class A: answer within 4 hours. Class B: within one work day |
| **To 3 May** | Faults of class A, B and C are repaired without extra cost. Wishes are not |
| **3 May** | One hour together: what broke, what people asked, what to do next |
| **Every month** | Libraries, test alarm, availability report, costs |
| **Every 3 months** | Practise a restore. Change passwords and secrets |

**The next steps, in this order:** lawyer → outside security test → 3 to 5 friendly companies, free, for a month → payment account → first paying
customer.
