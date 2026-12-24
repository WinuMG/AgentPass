# 09 — Test results

Run on 24 December 2026 on one laptop. "Before" is commit `af5efa4`.

## All tests

| Tests | Before | After | Result |
|---|---|---|---|
| Server (JUnit, real PostgreSQL and Redis) | 852 | 905 | VERIFIED PASS |
| Console (Vitest) | 73 | 79 | VERIFIED PASS |
| User pages (Vitest) | 113 | 117 | VERIFIED PASS |
| Tool server / MediBot / demo app (pytest) | 150 / 123 / 30 | 170 / 133 / 30 | VERIFIED PASS |
| Browser journeys on the running system | none | 24 | VERIFIED PASS on the final build |
| Whole MediBot story and parallel requests, two server copies | 1 | 6 | VERIFIED PASS, but run **before** the last small changes (FA-33, FA-35 to FA-37) |
| Checkstyle, SpotBugs, oxlint, TypeScript, ruff | 0 findings | 0 findings | VERIFIED PASS |

40 new server tests were first tried on the unfixed server: 15 failed, so those problems were real.

**Line coverage**, target 70% for the six core packages:

| oauth | oidc | keys | delegation | ciba | authn | whole server |
|---|---|---|---|---|---|---|
| 95.2% | 97.0% | 93.2% | 92.5% | 95.7% | 96.7% (passkeys 92.1%, 2-step 92.2%) | 94.4% |

## OpenID conformance

OpenID Foundation suite 5.3.4, plan "Basic Certification Profile". Every module: [results](../../tests/conformance/final/results.md).
This is a test run, **not a certification**.

| Passed | Warning | Skipped | Review | Failed | Total |
|---|---|---|---|---|---|
| 21 | 5 | 4 | 4 | **1** | 35 |

- **Failed: `ensure-request-without-nonce-succeeds-for-code-flow`.** On purpose for now. The suite sends no PKCE and no `nonce`. AgentPass
  lets an app turn PKCE off only if it then sends a `nonce` (OAuth 2.1, section 7.5.1). To be certified, this rule must be loosened.
  That is the owner's decision ([FA-40](11-fixes-and-changelog.md#fa-40)).
- **Review (4):** the suite wants a person to look at a screenshot. They were looked at: two show the login page asked for again, two show
  "Sign-in stopped" for an address that is not registered. All four are the expected page. The owner should confirm them.
- **Warnings (5):** allowed by the standard. The email is also in the ID token (2), there is no name or other profile data because
  AgentPass stores none (2), and there is no `acr` value (1).
- **Skipped (4):** address, phone, "all scopes" and unsigned request objects, which AgentPass does not offer.

## The brief's 23 user journeys

| Journey | Proof | Status |
|---|---|---|
| 1 Sign up, log in, log out | Journey 1 | VERIFIED PASS |
| 2 Passkey | 3, 20 | VERIFIED PASS |
| 3 2-step login | 4, 20 | VERIFIED PASS |
| 4 Admin manages an app | 7, 23 | VERIFIED PASS |
| 5–7 Code flow, tokens, refresh | 9 | VERIFIED PASS |
| 8 Refresh token reuse | `RefreshTokenTest`, e2e | VERIFIED PASS |
| 9 Admin registers an agent | 8 | VERIFIED PASS |
| 10–11 Limited consent, delegated tokens | 11 | VERIFIED PASS |
| 12–14 Doctors, booking, medicine | 11 | VERIFIED PASS |
| 15–17 Payment asked for, approved or denied, paid only when approved | 12, 13 | VERIFIED PASS |
| 18 Another patient's record | 14 | VERIFIED PASS |
| 19–20 Consent revoked and then refused | 15 | VERIFIED PASS |
| 21 Audit log | 16 | VERIFIED PASS |
| 22 Key change keeps tokens good | 19 | VERIFIED PASS |
| 23 Restart without losing data | Restart and restore tests in [10](10-deployment-readiness.md) | VERIFIED PASS |

In the journeys a script calls the tools in MediBot's place. The real Gemini was tried separately in the chat: it answered, refused another
patient's record, and said so honestly when the tool server was off. The phone in the journeys is Chrome with a virtual passkey.

## Not tested

A real phone · CI on GitHub · a real Kubernetes cluster · another computer · an outside penetration test.
