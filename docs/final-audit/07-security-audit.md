# 07 — Security

A defensive review and test on this computer only. The attacks, their defences and the test for each are in the
[threat model](../threat-model.md); this file says what was checked in the final audit and what is still open. Issues are in
[11](11-fixes-and-changelog.md).

**Result: no open Critical or High hole is known in AgentPass itself.** One library of the MediBot demo has known holes and no fixed
version ([FA-29](11-fixes-and-changelog.md#fa-29)); keeping it needs the owner's approval. This is what was found and tested, not
a promise that nothing else exists. No outside penetration test was done.

## Scans

| Scan | Result |
|---|---|
| OWASP ZAP baseline, `/login` | 0 High, 0 Medium, 3 Low, 62 checks passed ([report](../../tests/security/zap-report.html)). Run on an **earlier build of the same day**; the repeat on the final build did not finish, so that is NOT TESTED |
| Trivy, the four images: High and Critical holes with a fix | 0. Before: 39 in the console's first image, 6 in the server's |
| Trivy, the server's 155 Java libraries | 0. Before: two critical and one medium ([FA-04](11-fixes-and-changelog.md#fa-04)) |
| Python libraries (`pip-audit`) | 0, except `orjson` in MediBot (FA-29) |
| Secrets in the git history (gitleaks, 118 commits) | None found |
| Secrets in the logs of a full run (7 files, 1,030 lines) | None found |

The two Python images also have High or Critical Debian holes that Debian has not fixed yet (53 and 56). They are counted here so nobody
is surprised; the CI rule reports only what can be fixed.

## Checks

| Area | Status | How it was checked |
|---|---|---|
| Access without login, or to someone else's data | VERIFIED PASS | Everything not listed as public needs a login (`SecurityConfig`). Admin endpoints check the admin flag and a strong login on every request |
| Passwords, passkeys, 2-step login | FIXED AND VERIFIED | FA-06, FA-07, FA-23. No full login before the second step; a new session id at login |
| OAuth and OpenID Connect | VERIFIED PASS | Exact redirect addresses, PKCE S256, codes and refresh tokens used once even with parallel requests on two copies |
| Tokens and keys | VERIFIED PASS | ES256 only; private keys encrypted with AES-GCM; public parts only in `/jwks.json` |
| Agents and delegation | VERIFIED PASS | A token never holds more than request, agent, consent and API all allow |
| Approval of payments (CIBA) | FIXED AND VERIFIED | FA-09. Bound to one order, amount and payee; collected once; used once |
| MCP tools | FIXED AND VERIFIED | FA-01. Signature, issuer, audience, expiry and scope before every tool; own record only |
| AI risks | VERIFIED PASS | The AI never decides access. With the real Gemini, the trick request for another patient's record was refused |
| SQL injection, XSS, CSRF, open redirect, SSRF | VERIFIED PASS | Bound parameters only; no raw HTML in the pages; CSRF token on every change; fixed redirect targets; AgentPass fetches no address a client gives it |
| Secrets in code and configuration | VERIFIED PASS | Placeholders only in `.env.example`; public demo secrets exist only with the `dev` profile, which the normal set-up never turns on |
| Error messages | VERIFIED PASS | No stack trace or internal detail in any answer seen |
| Too many requests | FIXED AND VERIFIED | FA-06. Limits on login, sign-up, registration and wrong app secrets. A flood of valid requests must be limited at the ingress |

## Revocation, stated exactly

AgentPass itself, `/introspect` and payments refuse a revoked token at once. An API that checks only the signature accepts it until it
expires: at most 5 minutes for an agent's token, 15 for a person's.

## Accepted, for the owner to approve

`orjson` in MediBot (FA-29) · sign-up says when an email is taken · audit rows are kept forever · metrics have no login inside the cluster.
Reasons are in the [threat model](../threat-model.md#accepted-risks-and-gaps).
