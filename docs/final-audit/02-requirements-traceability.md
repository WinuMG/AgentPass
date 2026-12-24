# 02 — Every requirement, and where to see that it works

Requirements are those of the project documentation (3.1, 3.2) and of the work plan (Section 8). Test names can be searched
in the repository. "Journey" means a test in [`tests/browser/test_journeys.py`](../../tests/browser/test_journeys.py): a real
browser against the real system. Test results are in [09](09-testing-results.md), issues (FA-…) in
[11](11-fixes-and-changelog.md).

| Requirement | Priority | Status | Issues found and fixed |
|---|---|---|---|
| FR-01 Sign up, log in with email and password | Must | FIXED AND VERIFIED | FA-06, FA-33 |
| FR-02 Authorization Code flow with PKCE | Must | VERIFIED PASS | |
| FR-03 Access, ID and refresh tokens | Must | VERIFIED PASS | |
| FR-04 Public keys (JWKS) and discovery | Must | VERIFIED PASS | |
| FR-05 Refresh tokens change on every use; reuse is detected | Must | VERIFIED PASS | |
| FR-06 Client Credentials | Must | VERIFIED PASS | |
| FR-07 Passkeys | Should | FIXED AND VERIFIED | FA-07, FA-25, FA-37 |
| FR-08 2-step login (TOTP) | Should | FIXED AND VERIFIED | FA-07, FA-23, FA-26 |
| FR-09 Admin console | Must | FIXED AND VERIFIED | FA-03, FA-08, FA-14, FA-15, FA-24, FA-32, FA-34, FA-36 |
| FR-10 Agents with owner, scopes and end date | Must | FIXED AND VERIFIED | FA-32 |
| FR-11 Limited permissions for an agent, revocable any time | Must | FIXED AND VERIFIED | FA-26 |
| FR-12 Token Exchange (RFC 8693) | Must | VERIFIED PASS | |
| FR-13 Live approval of risky actions (CIBA) | Must | FIXED AND VERIFIED | FA-09 |
| FR-14 MCP authorization | Should | VERIFIED PASS | |
| FR-15 Audit log of every important event | Must | FIXED AND VERIFIED | FA-01, FA-06, FA-07, FA-16, FA-23 |
| FR-16 Revocation and introspection | Should | FIXED AND VERIFIED | FA-09 |
| FR-17 Signing key rotation | Should | FIXED AND VERIFIED | FA-07 |
| FR-18 Login with Google or GitHub | Could | NOT IMPLEMENTED | Optional, and "out of scope" in documentation 1.4 |

## Functional requirements

Each block says where the feature is, what is stored, and which tests show that it works, refuses and copes with odd cases.
Pages are in `server/src/main/frontend/src/pages` (user) and `console/src/pages` (admin); code is in
`server/src/main/java/lk/agentpass`.

**FR-01 Sign up and log in**
- *Where:* `SignupPage`, `LoginPage` → `POST /api/auth/signup`, `/login`, `/logout`, `GET /api/account` → `authn`
  (`SignupService`, `LoginService`, `LoginRateLimiter`, `SessionLogin`) → table `users`; sessions and counters in Redis.
- *Works:* `SignupTest`, `LoginTest`, journey 1. Argon2id: `storesAnArgon2idHashNeverThePassword`.
- *Refuses:* a wrong password and an unknown email get the same answer; the 6th try in 15 minutes is blocked even with the right
  password; 20 failures block an address; a request without the CSRF token fails.
- *Odd cases:* letter case in emails, very long passwords, a deleted user's open session, sign-up flood (new).

**FR-02 Authorization Code flow with PKCE**
- *Where:* `ConsentPage`, `OAuthErrorPage` → `GET`/`POST /authorize`, `/api/consent`, `POST /token` → `oauth`
  (`AuthorizeController`, `AuthorizeRequestValidator`, `ConsentController`, `AuthorizationCodeStore`, `Pkce`) → `clients`,
  `app_consents`; codes in Redis for 60 seconds.
- *Works:* `AuthorizeFlowTest`, `TokenEndpointTest`, journey 9; OpenID conformance.
- *Refuses:* another redirect address by one letter (our own error page, never a redirect), a used code, a wrong verifier, an
  answer replayed or given to an older request.
- *Odd cases:* one code used by many requests at once gives tokens once (`test_a_login_code_gives_tokens_once`, two server copies);
  a code used twice also stops what the first use got (`AuthorizationCodeReuseTest`). PKCE can be turned off only for a
  confidential app, and then a nonce is needed (`OptionalPkceTest`).

**FR-03 Tokens**
- *Where:* `POST /token`, `GET /userinfo` → `oauth/TokenService`, `AccessTokenVerifier`, `oidc/UserInfoController`.
- *Works:* `OidcFlowTest`, `TokenEndpointTest`, journey 9. ES256; access and ID token 15 minutes, an agent's token 5 minutes,
  refresh token 30 days.
- *Refuses:* `alg: none`, HS256 signed with the public key, a changed token, another issuer, an expired token, an ID token used as
  an access token, a token in the URL (`AccessTokenVerifierTest`, 25 cases).

**FR-04 Public keys and discovery**
- *Where:* `GET /jwks.json`, `/.well-known/openid-configuration`, `/.well-known/oauth-authorization-server` → `keys/JwksController`,
  `oidc/DiscoveryController`, `ServerMetadata`.
- *Works:* `OidcFlowTest.bothDiscoveryAddressesServeTheSameDocument`, `ServerMetadataTest.onlyImplementedFeaturesAreListed`.
- *Odd cases:* a false `Host` header does not change the document; private key parts are never in it (`KeyServiceTest`).

**FR-05 Refresh tokens**
- *Where:* `POST /token` → `RefreshTokenService`, `RefreshFamilies` → `refresh_tokens` (only the hash).
- *Works:* `RefreshTokenTest.refreshingThreeTimesGivesAChainOfNewTokens`, journey 9.
- *Refuses:* a reused token ends the whole family and its access tokens at once; another app's token; a wider scope.
- *Odd cases:* the same token used at once by many requests: at most one gets an answer
  (`test_a_refresh_token_is_exchanged_at_most_once`, two copies).

**FR-06 Client Credentials**
- *Where:* `POST /token` → `ClientAuthenticator`, `TokenController`. *Works / refuses:* `ClientCredentialsTest`,
  `ClientAuthenticatorTest` (23 cases). A program never gets a person's scopes and is not a person for `/userinfo`.

**FR-07 Passkeys**
- *Where:* `AccountPage`, `LoginPage` → `/api/account/passkeys…`, `/api/auth/passkey/…` → `authn.passkey` (Yubico library) →
  `passkeys`; challenges in Redis for 5 minutes, used once.
- *Works:* `PasskeyFlowTest` (30 cases with a real software authenticator), journey 3 in Chrome.
- *Refuses:* another website's passkey, no fingerprint or PIN, a replayed or foreign challenge, a counter that goes backwards,
  someone else's passkey, removing the last way to log in.

**FR-08 2-step login**
- *Where:* `TotpSetupPage`, `MfaPage` → `/api/account/totp…`, `/api/auth/mfa` → `authn.totp` → `totp_secrets` (encrypted).
- *Works:* `TotpFlowTest` (19 cases), journey 4.
- *Refuses:* a code used twice, five wrong codes, a second step after 5 minutes; between the two steps nobody is logged in.

**FR-09 Admin console**
- *Where:* Users, Apps, Agents, Consents and Audit pages → 28 `/admin/api` endpoints → `admin` (`AdminGuard` checks every request).
- *Works:* `AdminApiTest`, `AdminAgentApiTest`, 79 console tests, journeys 5 to 8, 16 to 18.
- *Refuses:* a normal user (403), an admin with only a password (403: a passkey or 2-step login is needed), a disabled admin, an admin
  removing their own rights, the last admin being removed (also by two requests at once).

**FR-10 Agents**
- *Where:* `AgentNew`, `Agents` → `/admin/api/agents…` → `agents` (`AgentService`, `AgentRules`, `AgentAccess`) → `agents`, `clients`.
- *Works:* `AdminAgentApiTest`, `AgentRulesTest`, journey 8.
- *Refuses:* no owner, an end date in the past or more than a year away, a risky scope outside the allowed ones (also refused by the
  database). A suspended or expired agent, or one whose owner is disabled, stops at once.

**FR-11 Permissions for an agent**
- *Where:* `ConsentPage`, `ConnectedAgentsPage` → `/api/consent`, `/api/account/agents…` → `consents` → `consents`; revocations also in
  Redis.
- *Works:* `AgentConsentFlowTest`, `ConsentRevocationTest`, journeys 11 and 15. The person chooses 1 hour, 1 day or 7 days.
- *Refuses:* risky scopes are never offered; nobody can revoke another person's consent, and the answer does not say it exists.
- *Odd cases:* revoked at one server copy, refused at once by the other (`test_a_revoked_agent_is_refused_by_every_copy_at_once`);
  still revoked when Redis has lost its data (`theDatabaseStillSaysRevokedWhenRedisForgets`).

**FR-12 Token Exchange**
- *Where:* `POST /token` → `delegation` (`TokenExchangeHandler`, `ScopePolicy`).
- *Works:* `TokenExchangeTest`: the token names the person (`sub`), the agent (`act`) and one API (`aud`), for 5 minutes.
- *Refuses:* scopes the person, the agent, the admin or the API does not allow; a risky scope (the answer names CIBA); another agent's
  or a person's token as the actor; a token given to another app; exchanging twice.

**FR-13 Live approval (CIBA)**
- *Where:* `ApproveInboxPage`, `ApproveDetailPage` → `POST /bc-authorize`, `/api/approvals…`, `POST /token` → `ciba` → requests in
  Redis for 2 minutes (only a hash of the ticket).
- *Works:* `CibaFlowTest` (21 cases), journeys 12 and 13. The person sees the amount and payee, and confirms with a passkey each time.
- *Refuses:* approving without a fresh passkey check, for someone else, twice, or after 2 minutes; polling too fast; more than 5 waiting
  requests.
- *Bound to one action:* the token names the order, amount and payee and works once. The tool server refuses another order, amount or
  payee (`test_an_approval_for_one_order_cannot_pay_another`, `test_a_wrong_amount_or_payee_is_refused_without_using_up_the_approval`).
- *Odd cases:* many requests at once make one decision, one token and one payment
  (`test_one_approval_one_decision_one_token_one_payment`).

**FR-14 MCP authorization**
- *Where:* `POST /register`, the `resource` parameter → `RegistrationController`; tool server: `/.well-known/oauth-protected-resource`,
  `tokens.py`, `gate.py`.
- *Works:* `RegistrationTest`, `ResourceIndicatorTest`, 170 tool-server tests, journeys 11, 12 and 14.
- *Refuses:* a token for another API, a missing scope (403 that names it), another patient's record, a second tool hidden in a batch.

**FR-15 Audit log**
- *Where:* `Audit` page → `GET /admin/api/audit` → `audit` (42 event types) → `audit_events`; a trigger refuses changes.
- *Works:* `AuditTrailTest.theWholeStoryIsInTheLogAndNoSecretEverIs`, `AdminAuditApiTest`, journey 16.
- *Refuses:* change, delete and empty (`theLogCannotBeChangedOrEmptied`); an action whose row cannot be saved is undone
  (`ChangesNeedTheirAuditRowTest`).

**FR-16 Revocation and introspection**
- *Where:* `POST /revoke`, `/introspect` → `RevocationService`, `IntrospectionController`.
- *Works / refuses:* `RevocationAndIntrospectionTest`, `CibaFlowTest`. Another app's token is left alone; only trusted APIs may ask.
- *Limit:* an API that only checks the signature accepts a revoked token until it expires, at most 5 minutes for an agent
  ([known limitations](../known-limitations.md)). MediBot asks AgentPass for every payment and can ask for any tool.

**FR-17 Signing key rotation**
- *Where:* daily job and `/admin/api/keys…` → `keys` (`KeyRotationService`, `KeyRotationJob`) → `signing_keys` (encrypted).
- *Works:* `KeyRotationTest`, journey 19: an old token stays good after the change.
- *Refuses:* steps out of order. Changes at the same moment leave one active key
  (`test_parallel_key_changes_leave_one_signing_key_and_good_tokens`).

## Quality targets

| Target | Status | Proof |
|---|---|---|
| Performance: 3,000+ requests a second, p99 under 20 ms on a laptop | CONFIRMED ISSUE (FA-31) | [08](08-performance-audit.md) |
| Security: RFC 9700, no secrets in logs, secrets hashed or encrypted | VERIFIED PASS | [07](07-security-audit.md) |
| Standards: OpenID Basic OP conformance | CONFIRMED ISSUE (FA-40) | `tests/conformance/final` |
| Reliability: stateless server, several copies | VERIFIED PASS | All parallel tests ran against two copies; one was stopped while in use |
| Observability: traces and a Grafana dashboard | Dashboard VERIFIED PASS, traces NOT TESTED again | `docs/images/grafana.png` |
| Portability: Docker Compose and a Helm chart | Compose FIXED AND VERIFIED (FA-02); chart NOT TESTED on a cluster | [10](10-deployment-readiness.md) |
| Code quality: 70%+ coverage on core packages, CI with tests and linter | VERIFIED PASS | [09](09-testing-results.md) |
