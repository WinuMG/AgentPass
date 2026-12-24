# 03 — The two web apps

| | User pages | Admin console |
|---|---|---|
| Folder | `server/src/main/frontend` | `console` |
| For | Everyone: login, account, permissions, approvals | Admins |
| Served by | AgentPass itself | Its own small nginx, under `/console` |
| Size | 30 files, 2,700 lines | 25 files, 3,500 lines |
| JavaScript to download | 302 kB (94 kB compressed) | 318 kB (97 kB compressed) |
| Stack | React 19, TypeScript, Vite 8 | the same |
| Status | FIXED AND VERIFIED | FIXED AND VERIFIED |

Every page is React. There is no Thymeleaf page or template left from the first design.

## Every page

"Journey" numbers are the tests in [`tests/browser/test_journeys.py`](../../tests/browser/test_journeys.py): a real Chrome against
the real system.

| Page | What a person does there | Journey |
|---|---|---|
| `/signup` | Create an account | 1 |
| `/login` | Log in with a password or a passkey | 1, 2, 3 |
| `/mfa` | Type the 2-step code | 4, 5 |
| `/account` | See and change passkeys and 2-step login, log out | 1, 3, 4, 20 |
| `/account/totp` | Turn on 2-step login | 4 |
| `/account/agents` | See and revoke agents | 15 |
| `/consent` | Allow or deny an app or an agent | 9, 10, 11 |
| `/approve`, `/approve/:id` | Approve or deny one action, made for a phone | 12, 13 |
| `/oauth/error` | Read why a login request was refused | 17 |
| Console: Users | Find, disable, enable, reset 2-step, delete | 5, 18, 21 |
| Console: Apps, New app, Edit app | Register, change, new secret, delete | 7, 23, 24 |
| Console: Agents, New agent | Register, suspend, activate, new secret, delete | 8, 22 |
| Console: Consents | Find and revoke | 22 |
| Console: Audit log | Filter, page through, open details | 16 |
| Console: "not an admin", "log in first", "stronger login needed" | Read why the console stays closed | 5, 6 |

The bare address leads to the account page or the login. A wrong address shows "This page is not available" (user pages) or leads to
Users (console). The list of routes exists once on each side, and `SpaPagesTest` checks that the server opens each one. Back, forward
and reload are part of journey 5.

## Problems found

| Issue | What was wrong | Status |
|---|---|---|
| [FA-32](11-fixes-and-changelog.md#fa-32) | No way to give an agent a new secret, although the page told admins to do it | FIXED AND VERIFIED |
| [FA-15](11-fixes-and-changelog.md#fa-15) | Console pages wider than a phone or tablet | FIXED AND VERIFIED |
| [FA-24](11-fixes-and-changelog.md#fa-24) | No delete button for users | FIXED AND VERIFIED |
| [FA-25](11-fixes-and-changelog.md#fa-25) | All "Remove" buttons read alike to a screen reader | FIXED AND VERIFIED |
| [FA-26](11-fixes-and-changelog.md#fa-26) | Two pages forgot where the person was going after logging in again | FIXED AND VERIFIED |
| [FA-33](11-fixes-and-changelog.md#fa-33) | The bare address and every wrong one showed Spring Boot's raw error page | FIXED AND VERIFIED |
| [FA-34](11-fixes-and-changelog.md#fa-34) | On a laptop, table buttons appeared only after scrolling sideways | FIXED AND VERIFIED |
| [FA-36](11-fixes-and-changelog.md#fa-36) | The browser's Back button did not work in the console's lists | FIXED AND VERIFIED |
| [FA-20](11-fixes-and-changelog.md#fa-20) | Vite version with a critical hole in its development server | FIXED AND VERIFIED |

FA-24 and FA-32 were found the same way: by comparing every admin endpoint with the buttons that call it. Both lists now match
([04](04-api-integration-audit.md)).

## Code

| Checked | Result |
|---|---|
| `any`, `@ts-ignore`, switched-off lint rules | None. Type assertions only where the browser's own types end (WebAuthn, JSON answers) |
| Text from others shown as HTML | None: no `dangerouslySetInnerHTML`; agent names and payment texts are plain text |
| Tokens or secrets in browser storage | None: no `localStorage` or `sessionStorage`. A new app secret lives in memory until "I have saved it" |
| Hard-coded addresses, mock data, `console.log`, TODO | None outside tests |
| `useEffect` (33) | Each request is cancelled or ignored when the page is left; no timer or listener stays behind |
| Double clicks | Buttons are off while a request runs; the server also accepts each decision only once |
| API errors | One client per app turns every problem into one `ApiError`; a page shows the server's own sentence |
| Largest file | `Audit.tsx`, 554 lines: filters, table and details panel of one page. Splitting it would not make it simpler |

**The two apps do not share code**, on purpose. They have different sessions, base paths and error rules, and together only about
150 lines are alike. A shared package would tie the console's releases to the server's.

## Look and use

- Journey 17 opens every page at 375, 768 and 1280 pixels and fails if one is wider than the screen or, on the desktop, hides a table's
  buttons. The pictures were also looked at; that is how FA-34 was found.
- Every field has a label, every icon button a name, tables have row and column headers, and the details panel closes with Escape and
  gives the focus back.
- Things that cannot be undone ask first; deleting asks for the name to be typed.
- **NOT TESTED:** a person using a screen reader, and browsers other than Chrome.

## Tests

User pages 117 in 16 files, console 77 in 10 files, both with their linter and a type-checked build. Results:
[09](09-testing-results.md).
