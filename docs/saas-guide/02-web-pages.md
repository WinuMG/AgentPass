# 2. Every web page

All pages of the finished product, in five groups. **Today** means it exists. **Change** means it exists and needs work.
**New** means it must be built.

| Group | Address | For | Code |
|---|---|---|---|
| Public website | `www.agentpass.example` | Everyone | `website/` (new) |
| Developer documentation | `www.agentpass.example/docs` | Developers | `website/` (new) |
| User pages | `acme.agentpass.example` | People who log in | `server/src/main/frontend` |
| Company console | `acme.agentpass.example/console` | The company's team | `console/` |
| Platform admin | `platform.agentpass.example/console/platform` | You, the operator | `console/` |

## 2.1 Rules for every page

**Five states.** A page is finished only when all five are designed and tested:

| State | What to show |
|---|---|
| Loading | The page frame at once, "Loading…" where the data goes. No jump when it arrives |
| Empty | What this list is for, and the button that adds the first item |
| Error | What happened and what to do. Keep what the person typed. Show the request id (`X-Correlation-Id`) |
| Not allowed | "Your role is Auditor. Ask an owner for access." Never a blank page |
| Done | A short confirmation, and focus on the next sensible place |

**Look.** Use the colours that already exist in `server/src/main/frontend/src/styles.css`: brand `#2563eb`, text `#0f172a`,
page `#f6f8fb`, error `#b91c1c`, success `#15803d`, corners of 10 pixels, with dark values for each. The console has slightly
different ones today (`--accent: #1f6feb`). Move both to one shared file when the website starts, so all three look like one
product.

**Behaviour.**

- One main button on each page. Dangerous buttons are red outlines, and deleting asks for the name to be typed, as the console
  already does.
- Tables become cards below 720 pixels.
- Filters and page numbers are in the address, so a view can be shared. The console already does this (`useListParams`).
- Secrets are shown once, in page memory only (`SecretOnce`).
- Times are in the reader's own time zone; the full time appears on hover.
- Pages never contain text that promises something untested. **No invented customers, quotes or numbers on the website.**

## 2.2 Public website

Goal: a visitor understands the product in 10 seconds and can start in 3 minutes.

| ID | Page | Address | What is on it |
|---|---|---|---|
| W-01 | Home | `/` | See the text below |
| W-02 | How it works | `/how-it-works` | The three flows as pictures: a person logs in, an agent acts, an agent asks. One example story: MediBot |
| W-03 | AI agents | `/ai-agents` | Own identity, end date, risky actions, approval, MCP servers. For developers of agents |
| W-04 | Prices | `/pricing` | Four plans, monthly or yearly, what counts as a user, common questions. Until a real payment account exists: "Free during the beta" |
| W-05 | Security | `/security` | How data is protected, separation of companies, test results, how to report a hole. Only what is true today |
| W-06 | Live demo | `/demo` | The 3-minute video, then a link to MediBot in a demo workspace that is emptied every night |
| W-07 | Contact | `/contact` | Form: name, email, message. Sends one email. Limited per address |
| W-08 | About | `/about` | Who makes it, why, how to reach us |
| W-09 | Changes | `/changelog` | What is new, by date. Made from `docs/release-notes.md` |
| W-10 | Terms | `/legal/terms` | Written or checked by a lawyer |
| W-11 | Privacy | `/legal/privacy` | What we keep, why, how long, who else sees it |
| W-12 | Data processing | `/legal/dpa` | The agreement business customers ask for, with the list of our suppliers |
| W-13 | Find my workspace | `/login` | Type the company name and go to its address, or get the list by email |
| W-14 | Create a workspace | `/signup` | See 2.3 |
| W-15 | Not found | `/404` | Search the documentation, go home |

**Home page, from top to bottom**

1. **Heading:** "Let AI agents act for your users. Safely."
   **Line below:** "Login for people, identity for agents, and a tap on the phone before anything risky."
   **Buttons:** *Create a workspace* (main), *Watch the 3-minute demo*.
   **Picture:** the real approval page on a phone: "MediBot asks: Pay LKR 1,450 to medibot-pharmacy".
2. **The problem**, in three short lines: agents get full access; nobody sees what they did; nobody agreed to it.
3. **What you get**, three blocks: *Login that just works*, *A small token per task*, *Approval on the phone*.
4. **Code:** ask for an approval in 8 lines of Python, with a tab for TypeScript. The same code the tests run.
5. **For MCP servers:** two sentences and a link to the quick start.
6. **Built on open standards:** OAuth 2.1, OpenID Connect, passkeys, Token Exchange, CIBA. No lock-in.
7. **Security:** what is encrypted, that the log cannot be changed, a link to W-05.
8. **Last call:** *Create a workspace. Free during the beta.*

**Technical needs:** ready-made HTML for each page, a title and description per page, a sitemap, a picture for shared links, no
tracking cookies (then no cookie banner is needed), under 150 KB of script on the home page.

## 2.3 Creating a workspace

| Step | Page | What happens | Watch out for |
|---|---|---|---|
| 1 | W-14 `/signup` | Work email, company name, address (`acme`), accept the terms | The address is checked while typing. Reserved words are refused (`www`, `api`, `platform`, `admin`, `login`, `docs`, `status`...) |
| 2 | "Check your email" | One link, valid for 24 hours | **Nothing is created yet.** Same page whether or not the email is known |
| 3 | `acme.agentpass.example/welcome` | Choose a password or passkey | The link works once |
| 4 | The same page | Add a passkey or 2-step login. **Not skippable**, because the console needs a strong login | Show the recovery codes |
| 5 | C-01 | The console, with the get-started list open | |

If someone else took `acme` between step 1 and 3, step 3 asks for another address and keeps the rest.

## 2.4 User pages

These carry the company's logo and colour (FR-40), with "Secured by AgentPass" at the bottom.

| ID | Page | Address | State | What it does or what changes | API |
|---|---|---|---|---|---|
| U-01 | Log in | `/login` | Change | Add *Forgot password?* (1.1), Google, GitHub and company login (5) | `/api/auth/login` |
| U-02 | Sign up | `/signup` | Change | Follow the workspace's rule (FR-32). Always answer "Check your email" | `/api/auth/signup` |
| U-03 | 2-step code | `/mfa` | Change | Add *Use a recovery code* (1.1) | `/api/auth/mfa/totp`, new `/api/auth/mfa/recovery` |
| U-04 | Forgot password | `/forgot-password` | New, 1.1 | One field. Always: "If this address has an account, we sent a link." | New `/api/auth/password/forgot` |
| U-05 | New password | `/reset-password` | New, 1.1 | New password twice. The page explains that other devices are logged out. An old link offers a new one | New `/api/auth/password/reset` |
| U-06 | Verify email | `/verify-email` | New, 1.1 | A *Confirm* button. Opening the link alone does nothing, because mail scanners open links | New `/api/auth/email/verify` |
| U-07 | Account | `/account` | Change | Split into Overview, Security, Agents, Apps, Privacy. It holds everything on one page today | `/api/account` |
| U-08 | 2-step set-up | `/account/totp` | Change | After the first right code, show the 10 recovery codes: copy, download, "I have saved them" | `/api/account/totp/confirm` |
| U-09 | Change password | `/account/password` | New, 1.1 | Current, new, repeat | New `/api/account/password` |
| U-10 | Connected agents | `/account/agents` | Today | | `/api/account/agents` |
| U-11 | Connected apps | `/account/apps` | New, 3 | Apps the person allowed, with *Remove*. Exists for agents only today | New `/api/account/apps` |
| U-12 | Privacy | `/account/privacy` | New, 3 | Name, download my data, delete my account | New `/api/account/export`, `DELETE /api/account` |
| U-13 | Consent | `/consent` | Change | Texts come from the company's own scopes (FR-28) | `/api/consent` |
| U-14 | Approvals | `/approve` | Change | *Install on this phone* and *Turn on notifications* (FR-39) | `/api/approvals` |
| U-15 | One approval | `/approve/:id` | Change | A table of the exact values for any action type (FR-29) | `/api/approvals/{id}` |
| U-16 | Accept invitation | `/invite` | New, 2 | "Priya invited you to Acme as Developer", then create the login | New `/api/auth/invitation` |
| U-17 | Welcome | `/welcome` | New, 3 | Steps 3 and 4 of 2.3 | New `/api/auth/welcome` |
| U-18 | Logged out | `/logged-out` | New, 5 | Which apps were logged out too | |
| U-19 | Something went wrong | `/oauth/error` | Today | | |

**The approval page matters most.** A person has 2 minutes, on a small screen, perhaps in a shop. In this order: who asks, what
exactly happens, the amount in large digits, the time left, *Approve with passkey*, *Deny*. Below that, small: "Did you not ask
for this? Deny it, and we tell your company." Test it with five people who know nothing about the project.

**A new page needs two lines of set-up:** add the address to `web/SpaPages.ROUTES` on the server and to
`server/src/main/frontend/src/routes.ts`. No test compares the two lists, so do not forget one.

## 2.5 Company console

Side menu, in this order: *Home · Users · Apps · Agents · APIs · Approvals · Consents · Audit log · Webhooks · Team ·
Settings · Billing*. People see only what their role allows.

| ID | Page | Address | State | What it does or what changes |
|---|---|---|---|---|
| C-01 | Home | `/console` | New, 3 | Get-started list until it is done, then the dashboard below |
| C-02 | Users | `/console/users` | Change | Add name, last login, *Invite*. Open a person to see logins, passkeys, consents |
| C-03 | One user | `/console/users/:id` | New, 3 | Everything support needs, and *Send reset link* instead of asking an admin to help by hand |
| C-04 | Apps | `/console/apps` | Change | Ready settings to copy for the chosen language |
| C-05 | Agents | `/console/agents` | Change | Warn 14 days before an agent's end date; *Renew* |
| C-06 | APIs and permissions | `/console/apis` | New, 2 | Create an API and its scopes: name, the text people read, normal or risky |
| C-07 | Action types | `/console/actions` | New, 2 | Fields and the sentence people approve, with a live picture of the phone |
| C-08 | Approval history | `/console/approvals` | New, 3 | Approved, denied, expired. Today this is only in the audit log |
| C-09 | Consents | `/console/consents` | Today | |
| C-10 | Audit log | `/console/audit` | Change | Export; how long rows are kept |
| C-11 | Signing keys | `/console/keys` | New, 2 | For `/admin/api/keys`, which works but has no page |
| C-12 | Webhooks | `/console/webhooks` | New, 4 | Address, events, secret, the last deliveries, *Send again* |
| C-13 | Team | `/console/team` | New, 2 | People with a role, open invitations |
| C-14 | Settings | `/console/settings` | New, 2 | Name, sign-up rule, session length. Later: look (3), company login (5), own domain (5), close the workspace (4) |
| C-15 | Billing | `/console/billing` | New, 4 | Plan, usage, next bill, invoices. Changing the card opens the payment provider's own page |
| C-16 | API keys | `/console/api-keys` | New, 5 | For scripts (FR-56) |

**Get-started list (C-01):** 1. Create your first app. 2. Copy the settings into the sample project. 3. Log in with a test user.
4. Create an agent. 5. Approve your first action on your phone. Each one ticks itself when it has really happened, read from the
audit log.

**Dashboard (C-01):** people active in the last 30 days, logins today with the share that failed, active agents, approvals this
week by result, *needs attention* (agents that end soon, blocked token reuse, failing webhooks), and the last 10 events.

## 2.6 Developer documentation

Written in Markdown inside `website/`, with search and a copy button on each example.

| ID | Page | Address | What is on it |
|---|---|---|---|
| DOC-01 | Start | `/docs` | "What do you want to do?" with four choices |
| DOC-02 | Quick start: log people in | `/docs/quickstart/login` | From zero to a login in a sample app, in Python and TypeScript |
| DOC-03 | Quick start: protect an API | `/docs/quickstart/api` | Check a token in 5 lines |
| DOC-04 | Quick start: an AI agent | `/docs/quickstart/agent` | Exchange a token, call a tool |
| DOC-05 | Quick start: approvals | `/docs/quickstart/approvals` | Ask, wait, use the token once |
| DOC-06 | Quick start: MCP server | `/docs/quickstart/mcp` | Based on `medibot/mcp-server` |
| DOC-07 | Ideas explained | `/docs/concepts` | Workspaces, tokens, scopes, consent, delegation, risky actions |
| DOC-08 | API reference | `/docs/api` | From `docs/api-reference.md`, later from the code |
| DOC-09 | SDKs | `/docs/sdks` | Install and use |
| DOC-10 | Webhooks | `/docs/webhooks` | Events, checking the signature (release 4) |
| DOC-11 | Errors | `/docs/errors` | Every `error` and `code`: cause and cure |
| DOC-12 | Going live | `/docs/production` | Checklist: secrets, redirect addresses, token checks, roles |

The errors page is the one developers find through a search engine, so give each error its own heading.

## 2.7 Platform admin

Only for members of the operator's own workspace. The normal console hides these pages for everybody else, and the server refuses
the requests.

| ID | Page | What it does |
|---|---|---|
| P-01 | Workspaces | Search by name, address or owner's email. Plan, status, users, last activity |
| P-02 | One workspace | Usage and bills. *Suspend*, *Restore*, *Change limits*. **No list of its users** |
| P-03 | Support access | Ask the owner for access. The owner accepts for 1 hour, and both sides see it in the audit log |
| P-04 | Health | Waiting emails, failed webhooks, jobs, links to Grafana |
| P-05 | Abuse | New workspaces by address and day, sign-ups that look automatic |

## 2.8 Emails

Plain and short, as text and HTML. The company's name is in the sender name, for example "Acme (via AgentPass)".

| ID | Email | Sent when | Link valid | Release |
|---|---|---|---|---|
| E-01 | Reset your password | FR-20 | 30 minutes | 1.1 |
| E-02 | Confirm your email address | Sign-up, or on request | 24 hours | 1.1 |
| E-03 | Your password was changed | FR-23, FR-20 | | 1.1 |
| E-04 | A passkey was added or removed | FR-24 | | 1.1 |
| E-05 | 2-step login was turned on or off | FR-24 | | 1.1 |
| E-06 | A recovery code was used, N left | FR-22 | | 1.1 |
| E-07 | You are invited to Acme | FR-27 | 7 days | 2 |
| E-08 | You already have an account | Sign-up with a known email (FR-32) | | 2 |
| E-09 | Create your workspace | FR-34 | 24 hours | 3 |
| E-10 | An agent is waiting for your approval | FR-39, when push is off. No details in the email | 2 minutes | 3 |
| E-11 | An agent's permission ends in 14 days | To its owner | | 3 |
| E-12 | Payment failed, plan changed, receipt | FR-43. The provider sends receipts | | 4 |
| E-13 | Your workspace will be deleted on (date) | FR-48 | 30 days | 4 |

Every security email ends with: "Was this not you? Reset your password now", and names the time, the kind of browser and the IP
address. It never contains a password, a code or a token other than the link itself.
