# Threat model (STRIDE)

What an attacker could try against AgentPass, where, how AgentPass stops it, and **the test that proves it**. Each
STRIDE letter has its own section (documentation Section 12). A defence without a test is listed under "Accepted
risks and gaps", not here.

Test names: Class.method is a JUnit test in `server/src/test`; file.py::test_name is a pytest test in
`medibot/` or `tests/`. Every name in this file exists: `python tests/security/check_threat_model.py` checks it, and
fails if a test is renamed or removed.

Last reviewed: 2026-12-31.

## Scope and what we protect

| Asset | Why it matters | Where it lives |
|---|---|---|
| Signing keys | Whoever has one can mint any token | `signing_keys`, private part AES-GCM encrypted with the master key |
| Master key (`AGENTPASS_MASTER_KEY`) | Opens the signing keys and TOTP secrets | Environment only, never in git or the database |
| Passwords, TOTP secrets, passkeys | Prove who a user is | Argon2id hashes; TOTP encrypted; passkeys public part only |
| Access, ID and refresh tokens | Act as the user or the agent | Access/ID: signed JWTs, never stored; refresh: SHA-256 hash only |
| Client secrets | Prove which app or agent calls | SHA-256 hash only, shown once |
| Consents and CIBA approvals | What an agent may do for whom | `consents` table; tickets in Redis (hash of `auth_req_id`) |
| Audit log | Proof of who did what | `audit_events`, append-only (trigger) |

## Trust boundaries

```
 Browser (user, admin) ──HTTPS──► AgentPass :8080 ──► PostgreSQL, Redis   (private network)
 Apps and AI agents   ──HTTPS──► AgentPass :8080
 APIs (MediBot tools) ──HTTPS──► AgentPass /internal/api/tool-authorizations, /jwks.json, /audit/events
 Prometheus           ────────► AgentPass :9091 /actuator   (inside the cluster only)
```

Everything that crosses into AgentPass from the left is untrusted: browsers, apps, agents (and the AI inside them),
and request headers such as `X-Forwarded-For` (trusted only from `AGENTPASS_TRUSTED_PROXIES`).

## S: Spoofing (pretending to be someone else)

| Attack | Where | Defence | Test |
|---|---|---|---|
| Guess a user's password | `POST /api/auth/login` | Argon2id; 5 failures per email and 20 per IP in 15 min, then blocked even with the right password | `LoginTest.sixthAttemptIsBlockedEvenWithTheRightPassword`, `LoginTest.oneIpAddressTryingManyEmailsIsBlocked`, `SecurityChecklistTest.tooManyLoginAttemptsAreRateLimited` |
| Find out which emails have accounts | Login, CIBA | Same answer and same work for unknown email and wrong password | `LoginTest.wrongPasswordAndUnknownEmailGetTheSameAnswer`, `CibaFlowTest.anUnknownEmailAndAUserWhoNeverAllowedTheAgentGetTheSameAnswer` |
| Replay a passkey answer, or use a passkey from another site | `/api/auth/passkey/*` | WebAuthn challenge used once; origin and RP ID checked; user verification required | `PasskeyFlowTest.aLoginAnswerCannotBeReplayed`, `PasskeyFlowTest.aPasskeyMadeOnAnotherSiteIsRefused`, `PasskeyFlowTest.aPasskeyWithoutUserVerificationIsRefused` |
| Brute-force or reuse a TOTP code | 2-step login | 5 wrong codes end the attempt; a code works once, even in two parallel logins | `TotpFlowTest.fiveWrongCodesSendTheUserBackToLogin`, `TotpFlowTest.aCodeWorksOnlyOnce`, `TotpFlowTest.twoParallelLoginsWithOneCodeLetOnlyOneIn` |
| Pose as an app or agent | `/token`, `/revoke`, `/introspect`, `/bc-authorize` | Client secret (constant-time compare); unknown client and wrong secret answer the same | `ClientAuthenticatorTest.wrongSecretAndUnknownClientGetTheSameAnswer`, `TokenEndpointTest.wrongSecretAndUnknownClientGetTheSameAnswer` |
| Steal a login code and swap it in (code injection) | `/token` | PKCE (S256) required for public apps and by default; a wrong verifier burns the code | `TokenEndpointTest.wrongVerifierIsRefusedAndBurnsTheCode`, `SecurityChecklistTest.aWrongCodeVerifierIsRefused` |
| Send the code to the attacker's site | `/authorize` | Redirect URI must match exactly (loopback may change only its port) | `AuthorizeRequestValidatorTest.badRedirectUriIsCheckedBeforeEverythingElse`, `RedirectUrisTest`, `SecurityChecklistTest.aRedirectUriThatIsNotAnExactMatchIsRefused` |
| Fake answer to an app that logs users in (mix-up, forged callback) | Apps | `iss` and `state` on every redirect; MediBot checks `state`, `iss`, `nonce`, audience and `at_hash` | `AuthorizeRedirectsTest.codeStateAndIssuerAreAdded`, `medibot/agent/tests/test_web.py`, `medibot/agent/tests/test_oauth.py` |
| A user's own token used as the agent ("actor") | Token Exchange | The actor token must be the agent's own machine token | `TokenExchangeTest.aPersonsTokenIsNotAnActor`, `TokenExchangeTest.anotherAgentsTokenIsNotThisAgentsActor` |
| Forge `X-Forwarded-For` to dodge limits or fake the audit IP | Every request | Header trusted only from configured proxies | `ClientAddressTest.aNewForwardedAddressForEveryRequestDoesNotEscapeTheLimit`, `TrustedProxyClientAddressTest` |

## T: Tampering (changing data or tokens)

| Attack | Where | Defence | Test |
|---|---|---|---|
| Get a yes for one booking and make another (another doctor or time) | `/bc-authorize`, tools | AgentPass writes what the person reads from the fields themselves, and compares the approval with what the tool is about to do, from the tool's own data | `PolicyCheckTest.aBookingWaitsForAnApprovalOfExactlyThatDoctorAndTime`, `AppointmentDetailsTest` |
| Use one approval many times at the same moment | Every tool | Using it up is one atomic step | `ToolAuthorizationTest.twentyUsesOfOneApprovalAtTheSameMomentAllowOnePayment` |
| Save a policy or a limit over a newer one of somebody else | Console | Each change names the version it is based on; an old one is refused | `PolicyApiTest`, `AgentLimitApiTest.aChangeBasedOnAnOldVersionIsRefused` |
| Edit a token's payload (add `payments:write`) | Every token check | ES256 signature checked over header and payload | `AccessTokenVerifierTest.aChangedPayloadIsRefused`, `SecurityChecklistTest.anAlgNoneTokenOrAChangedPayloadIsRefused` |
| `alg: none`, or HS256 with the public key as the secret | Every token check | Only ES256 accepted; key chosen by `kid` from AgentPass's own keys | `AccessTokenVerifierTest.algNoneIsRefused`, `AccessTokenVerifierTest.hs256SignedWithThePublicKeyIsRefused`, `AccessTokenVerifierTest.aMissingKidIsRefused` |
| Token from another issuer, another key, expired or "from the future" | Every token check | `iss`, `exp`, `iat` and required claims checked | `AccessTokenVerifierTest.aWrongIssuerIsRefused`, `AccessTokenVerifierTest.aTokenFromAnotherKeyIsRefused`, `AccessTokenVerifierTest.anExpiredTokenIsRefused`, `AccessTokenVerifierTest.aTokenIssuedInTheFutureIsRefused` |
| Tamper with stored encrypted secrets (signing key, TOTP) | Database | AES-GCM with a per-row context: any changed byte, or another row's context, is refused | `SecretBoxTest.changingAnyOneByteIsDetected`, `SecretBoxTest.wrongContextIsRefused`, `TotpFlowTest.anEncryptedSecretOpensOnlyForItsOwnUser` |
| Make the user approve one payment and pay another | CIBA, MediBot `pay` | The approval names one order, amount and payee (RFC 9396); the token carries them; `pay` refuses anything else | `CibaFlowTest.aNamedPaymentIsWhatKasunSeesWhatTheTokenSaysAndWhatTheApiIsTold`, `medibot/mcp-server/tests/test_orders_and_payments.py::test_an_approval_for_one_order_cannot_pay_another` |
| Cross-site request (CSRF) from another site's page | Page API (`/api/*`, `/admin/api/*`) | Readable `XSRF-TOKEN` cookie must be echoed in `X-XSRF-TOKEN`; JSON only | `CsrfCookieTest.postWithoutTheHeaderIsRefusedEvenWithTheCookie`, `AdminApiTest.everyChangeNeedsTheCsrfToken`, `RolePermissionTest.everyChangeInTheConsoleNeedsTheCsrfToken`, `SecurityChecklistTest.aLoginWithoutTheXsrfHeaderIs403`, `SecurityChecklistTest.aPlainHtmlFormPostToTheApiIs415` |
| Inject HTML or hidden characters into an approval message | `/bc-authorize` `binding_message` | Plain-text rules; anything else refused, never shown | `BindingMessagesTest`, `CibaFlowTest.eachBadRequestSaysWhatIsWrong` |
| Script injection (XSS) or framing (clickjacking) of the pages | All pages | CSP `default-src 'self'`, `frame-ancestors 'none'`, no inline scripts; React escapes output | `SecurityChecklistTest.pagesAndApiAnswersCarryTheSecurityHeaders` |

## R: Repudiation ("I never did that")

| Attack | Where | Defence | Test |
|---|---|---|---|
| "The agent did it, not me" | Every agent action | Audit row with user, agent, scopes, time and IP; delegated tokens name both (`sub`, `act`) | `CibaFlowTest.theWholeAgentStoryIsInTheLogInOrder`, `TokenExchangeTest.theNewTokenActsForKasunAtOneApiWithOnlyAllowedScopes` |
| Delete or change audit rows | Database | Trigger refuses UPDATE, DELETE and TRUNCATE | `AuditTrailTest.theLogCannotBeChangedOrEmptied` |
| Hide a refused attempt by rolling the work back | Audit service | Refusals are written in their own transaction | `AuditTrailTest.aRefusalSurvivesWhenTheWorkAroundItRollsBack` |
| An admin denies an action | Admin API | Every admin change names the admin | `AuditTrailTest.adminActionsNameTheAdmin` |
| A blocked tool call leaves no trace | MediBot tools | The tool server reports it to `POST /audit/events` (trusted APIs only, always "denied") | `AuditEventsControllerTest`, `medibot/mcp-server/tests/test_attacks.py::test_kasuns_token_asking_for_nimals_record_is_403_and_reported` |
| Change a policy or a limit without a trace | Console | The change and its audit row, with the values before and after, are saved together or not at all | `PolicyApiTest.withoutItsAuditRowNoPolicyChanges`, `AgentLimitApiTest.withoutItsAuditRowTheLimitStays` |
| An allowed tool call leaves no trace | MediBot tools | Every tool waits until AgentPass has written the audit row and said yes; no answer, no action | `AuditEventsControllerTest.anAllowedCallIsASuccessRowWithTheUserAgentAndTool`, `medibot/mcp-server/tests/test_freshness.py::test_without_an_answer_no_tool_does_anything` |
| A security change survives although its audit row could not be written | Sign-up, keys, passkeys, 2-step login | Both are one transaction: the change is undone | `ChangesNeedTheirAuditRowTest` |
| An audit row cannot be tied to the server's log lines | Every request | A request id made by AgentPass in the answer, the row and each log line; one sent by the caller is ignored | `CorrelationIdTest.theAuditRowHasTheIdOfTheAnswerAndTheConsoleShowsIt`, `CorrelationIdTest.anIdSentByTheCallerIsIgnoredAndEveryRequestGetsItsOwn` |
| Key changes without a trace | Key rotation | `key.created`, `key.promoted`, `key.deleted` with admin or scheduler | `AdminKeyApiTest.anAdminRotatesPromotesAndDeletesAKey`, `KeyRotationTest.cleanupDeletesARetiredKeyOnlyAfterItsTokensHaveExpired` |

## I: Information disclosure (leaking secrets)

| Attack | Where | Defence | Test |
|---|---|---|---|
| Tokens or secrets in the logs | Logs | Tokens, secrets and passwords never logged; `toString()` prints no token; log scan after a full demo | `TokenRedactionTest.aTokenAnswerPrintsWithoutAnyToken`, `LoginTest.neverEchoesThePassword`, `AuditTrailTest.theWholeStoryIsInTheLogAndNoSecretEverIs`, `tests/security/check_logs.py` |
| Tokens cached by a browser or proxy | `/token` | `Cache-Control: no-store` and `Pragma: no-cache` on every answer, errors included | `TokenEndpointTest.answersSpringGivesBeforeTheEndpointRunsAreNotCachedEither`, `SecurityChecklistTest.tokenAnswersAreNeverCached` |
| Secrets in URLs (logs, Referer) | `/token` | Parameters in the URL refused; `Referrer-Policy: no-referrer` | `TokenEndpointTest.parametersInTheUrlAreRefused`, `SecurityChecklistTest.pagesAndApiAnswersCarryTheSecurityHeaders` |
| Database dump reveals secrets | Database | Passwords Argon2id; client secrets and refresh tokens SHA-256; private keys encrypted | `RefreshTokenTest.loginGivesARefreshTokenStoredOnlyAsAHash`, `KeyServiceTest.theStoredPrivateKeyIsEncrypted`, `AdminApiTest.theUserListNeverShowsPasswordHashes` |
| Key material through the API | `/jwks.json`, `/admin/api/keys` | Public keys only; the admin list shows kids and times only | `KeyServiceTest.jwksShowsOnePublicEcKey`, `AdminKeyApiTest.anAdminRotatesPromotesAndDeletesAKey` |
| Metrics show traffic and endpoints to anyone | `/actuator/prometheus` | Served only on the management port (never public); labels from fixed lists, no user data | `ManagementPortTest.thePublicPortNeverServesActuator`, `AuditMetricsTest.unknownValuesBecomeOtherSoUserInputIsNeverALabel` |
| A signing key leaks | Keys | Rotate, promote at once, delete the leaked key: its tokens stop | `KeyRotationTest.aTokenFailsOnceItsKeyIsDeleted` |
| Agent tokens reach the browser | MediBot agent | Tokens stay on the server side | `medibot/agent/tests/test_web.py::test_no_page_ever_shows_a_token` |

## D: Denial of service

| Attack | Where | Defence | Test |
|---|---|---|---|
| Flood login with guesses | Login, passkey, TOTP | Per-email and per-IP limits in Redis | `LoginTest.oneIpAddressTryingManyEmailsIsBlocked`, `PasskeyFlowTest.tooManyFailuresBlockTheIpAddress` |
| Create thousands of accounts, or test which emails exist in bulk | Sign-up | 20 tries per IP per hour, counted before the costly password hash; one audit row per block | `SignupTest.oneAddressCanOnlyTrySoManySignUpsAnHour` |
| Two admins lock everyone out by removing each other | Admin API | The last-admin check locks the admin rows | `AdminApiTest.twoAdminsRemovingEachOtherAtOnceLeaveOneAdmin` |
| Register thousands of apps | `POST /register` | 10 per IP per hour | `RegistrationTest.oneAddressMayAskTenTimesAnHour` |
| Flood one user with approval requests | `/bc-authorize` | At most 5 waiting requests per user; `slow_down` for fast polling | `CibaFlowTest.atMostFiveRequestsWaitForOneUser`, `CibaFlowTest.whileKasunThinksTheAgentHearsPendingOrSlowDown` |
| An agent in a loop does something hundreds of times | Every tool | At most 60 calls a minute for each agent, or what the administrator chose; counted in one atomic step, so parallel calls do not slip through | `AgentLimitTest.elevenCallsAtTheSameMomentWithALimitOfTenGiveTenActions`, `tests/e2e/test_parallel_requests.py` |
| Fill the audit log, or stop an agent, by repeating an old stolen token | Every tool | Dead tokens never count for the agent's limit, and at most 10 of their refusals a minute are written down | `AgentLimitTest.aStoppedAgentInALoopNeitherFillsTheLogNorUsesUpItsLimit`, `AgentLimitTest.onlyTheFirstCallOverTheLimitIsWrittenDown` |
| Huge tokens to burn CPU | Every token check | Size checked before parsing | `AccessTokenVerifierTest.anOversizedTokenIsRefusedBeforeParsing` |
| Made-up `kid`s to hammer the database | Every token check | Unknown kids reload keys at most once per 5 s | `AccessTokenVerifierTest.unknownKidsReloadTheKeysAtMostOncePerInterval` |
| Use a token or an approval again after the agent was suspended | Every tool, `/introspect`, `/userinfo`, `/token` | The agent's number is in each of them; suspending changes it, and activating does not change it back | `KillSwitchTest` |
| Guess an app's secret | `/token`, `/introspect`, `/revoke`, `/bc-authorize`, `/audit/events` | After 50 wrong app secrets from one IP address in 15 minutes, further wrong ones from it get `429`; the right secret always works, so nobody can lock a real app out; audited once | `ClientAuthRateLimitTest.afterTheLimitWrongSecretsGet429ButTheRightSecretStillWorks`, `ClientAuthRateLimitTest.theBlockIsInTheAuditLog`, `ClientAuthLimiterTest.askingWhetherAnAddressIsBlockedNeverCallsRedis` |
| Flood MediBot's login | MediBot agent | Capped pending logins and sessions; 20 login starts per address per minute | `medibot/agent/tests/test_web.py::test_too_many_login_starts_from_one_address_are_slowed_down`, `medibot/agent/tests/test_sessions.py` |

## E: Elevation of privilege (getting more rights)

| Attack | Where | Defence | Test |
|---|---|---|---|
| Agent asks for scopes the user did not allow | Token Exchange | Refused, never trimmed, and logged as denied | `TokenExchangeTest.anAgentAskingForAScopeKasunDidNotAllowIsRefusedNotTrimmed`, `SecurityChecklistTest.anAgentAskingForUnconsentedScopesIsRefused` |
| Risky scope without the user's approval | Token Exchange, CIBA | Risky scopes only through CIBA, approved with the user's passkey each time | `TokenExchangeTest.aRiskyScopeIsNeverExchangedAndNamesCiba`, `CibaFlowTest.approvingNeedsAFreshConfirmationWithKasunsOwnPasskeyEachTime` |
| Token for one API used at another | Resource servers | `aud` is one API; others refuse it | `ResourceIndicatorTest.aTokenForTheMediBotToolsWorksThereAndNowhereElse`, `AccessTokenVerifierTest.anExpectedAudienceIsEnforced`, `SecurityChecklistTest.aTokenForOneApiIsRefusedByAnother` |
| One trusted API uses up another API's payment token | `/introspect` | With an owner set for the resource (`AGENTPASS_MCP_CLIENT_ID`), only that API can | `CibaFlowTest.anotherTrustedApiCannotUseUpAPaymentToken` |
| Agent skips delegation by asking for the API at login | `/authorize` | Agents may not ask for a `resource` there | `ResourceIndicatorTest.anAgentCannotSkipDelegationByAskingForTheApiAtLogin` |
| Widen scopes on refresh | `/token` refresh | Can only narrow; admin removals apply at the next refresh | `RefreshTokenTest.scopeCannotBeWidened`, `RefreshTokenTest.aScopeTheAdminRemovedIsGoneAtTheNextRefresh` |
| Stolen refresh token used after the real app used it | `/token` refresh | Reuse revokes the whole family and its access tokens | `RefreshTokenTest.aReusedTokenAlsoStopsTheAccessTokensOfItsFamilyAtOnce`, `SecurityChecklistTest.aReusedRefreshTokenRevokesTheWholeFamily` |
| Login code used twice (stolen) | `/token` | Second use refused and everything from the first use revoked | `AuthorizationCodeReuseTest.aCodeUsedTwiceStopsEverythingTheFirstUseGot`, `SecurityChecklistTest.aLoginCodeWorksOnceAndNotAfterSixtySeconds` |
| Machine token used as a person | `/userinfo`, tools | Machine tokens have no user scopes and no `sub` user | `ClientCredentialsTest.userScopesAreNeverGivenToAMachine`, `ClientCredentialsTest.aMachineTokenIsNotAPersonForUserinfo` |
| Self-registered app gets dangerous rights | `POST /register` | No risky scopes, no machine grants, PKCE always | `RegistrationTest.eachBadRegistrationSaysWhatIsWrong` |
| Normal user, or password-only admin, uses the admin API | `/admin/api/*` | Admin flag plus a strong login (passkey or password + TOTP) | `AdminApiTest.aNormalUserIs403`, `AdminApiTest.anAdminWithOnlyAPasswordLoginIsRefused` |
| A developer or auditor does more than their role allows | `/admin/api/*` | Every address names one permission; one that names none is refused for everybody | `RolePermissionTest.everyAdminEndpointIsOpenToExactlyTheRolesInTheTable`, `RolePermissionTest.anEndpointThatForgotItsPermissionIsRefusedEvenForAnAdministrator` |
| A developer looks at or registers agents for somebody else | `/admin/api/agents` | Another person's agent is `404`, like one that does not exist; the owner is always the developer | `RolePermissionTest.aDeveloperSeesOnlyTheirOwnAgentsAndAnotherOneIsLikeNoAgent`, `RolePermissionTest.aDeveloperIsAlwaysTheOwnerAndCannotLearnWhoHasAnAccount` |
| Go around a policy with an approval | Every tool | A no is decided before the approval is looked at | `PolicyCheckTest.outsideTheHoursABookingIsRefusedAlsoWithAnApproval` |
| Break a policy so that it no longer stops anything | Database | A policy that cannot be read refuses everything | `PolicyCheckTest.aPolicyNobodyCanReadStopsTheWholeAgent` |
| Learn from the playground, or use it to act | `/admin/api/policies/simulate` | It makes no token, uses no approval and counts no call; only for people who may read policies | `PolicySimulationTest.itDoesNothing` |
| Ask for a yes from the internet | `/internal/api/tool-authorizations` | Only trusted APIs, with their own secret; the Helm chart's ingress does not publish `/internal` | `ToolAuthorizationTest.onlyATrustedApiMayAsk` |
| AI tricked into reading another patient's record | MediBot tools | Tools act on the token's own user only; 403 and an audit row | `medibot/mcp-server/tests/test_attacks.py::test_kasuns_token_asking_for_nimals_record_is_403_and_reported`, `tests/e2e/test_medibot_story.py` |

## The documentation's security checklist (Section 11.3)

Each item has one attacker-style test in `SecurityChecklistTest` (over HTTP, against the whole app), next to the
deeper tests in the tables above.

| Item | Test |
|---|---|
| A login code cannot be used twice, or after 60 seconds | `SecurityChecklistTest.aLoginCodeWorksOnceAndNotAfterSixtySeconds` |
| Wrong `code_verifier` is rejected | `SecurityChecklistTest.aWrongCodeVerifierIsRefused` |
| A `redirect_uri` that is not an exact match is rejected | `SecurityChecklistTest.aRedirectUriThatIsNotAnExactMatchIsRefused` |
| A token with `alg: none` or a changed payload is rejected | `SecurityChecklistTest.anAlgNoneTokenOrAChangedPayloadIsRefused` |
| A reused refresh token revokes the whole family | `SecurityChecklistTest.aReusedRefreshTokenRevokesTheWholeFamily` |
| An agent asking for scopes the user did not consent to is rejected | `SecurityChecklistTest.anAgentAskingForUnconsentedScopesIsRefused` |
| A token for one audience is rejected by a different resource server | `SecurityChecklistTest.aTokenForOneApiIsRefusedByAnother` |
| Too many login attempts are rate limited | `SecurityChecklistTest.tooManyLoginAttemptsAreRateLimited` |

Plus: login without `X-XSRF-TOKEN` is 403 (`SecurityChecklistTest.aLoginWithoutTheXsrfHeaderIs403`), a plain HTML
form post to the JSON API is 415 (`SecurityChecklistTest.aPlainHtmlFormPostToTheApiIs415`), security headers are
present (`SecurityChecklistTest.pagesAndApiAnswersCarryTheSecurityHeaders`) and `/token` is never cached
(`SecurityChecklistTest.tokenAnswersAreNeverCached`). The OWASP ZAP baseline scan is in
[tests/security](../tests/security/README.md).

## Accepted risks and gaps

Known, written down on purpose, each with what limits the harm:

- **APIs that check JWTs only by signature** accept a revoked token until it expires (15 minutes; agent tokens 5).
  AgentPass's own endpoints and `/introspect` refuse it at once, and so do the MediBot tools, which ask AgentPass before
  every action (`medibot/mcp-server/tests/test_freshness.py::test_a_dead_token_stops_every_tool_at_once`).
- **`/token` limits wrong app secrets, not traffic.** Wrong secrets are limited per IP address (table above); a flood
  of valid requests costs CPU, not guesses, so put a request-rate limit at the ingress in production. Load numbers:
  `docs/review/system-hardening/03-performance-optimization.md`.
- **Sign-up tells whether an email has an account** ("already used"). AgentPass sends no email, so it has no other way to
  tell the person. The limit of 20 tries per address per hour slows bulk checking but does not hide a single email.
- **Audit rows are kept forever.** The table is append-only and has no retention rule; the client decides how long to
  keep it and how to archive it.
- **Metrics have no login.** Anything inside the cluster can read `/actuator/prometheus` on the management port.
  Limit it with a NetworkPolicy that fits the cluster; the chart does not ship one.
- **Redis data loss** would forget revoked token ids until they expire; production Redis needs persistence
  (ADR 0004).
- **Anyone can register an app** (`POST /register`, rate limited per IP). Its name is unchecked, so the consent page
  warns that it registered itself and shows where the user is sent back. Unused self-registered apps are not cleaned
  up automatically yet.
- **A yes is good for one action, also when the agent is suspended a moment later.** The tool that already got it finishes.
  Every question after the suspension is refused.
- **An administrator can do everything**, also switch off a policy or a limit. Each change is in the audit log with their name.
- **Prompt injection:** the AI can be talked into something the user did not ask for, within the scopes the user
  allowed (booking a slot, say). Tools are limited to the user's own data, payments need a fresh approval on the
  phone, and the model is told tool results are data, not instructions; this narrows the harm but cannot remove it.
- **Browser sessions are kept in Redis** (Spring Session), so any server copy serves any user and a restart keeps
  people logged in (`RedisSessionTest.aLoginOnOneServerCopyWorksOnTheOther`). If Redis is down, logins and pages that
  need a session fail closed. MediBot's sessions and token cache are still in its own memory (one MediBot copy).
- **Short-lived caches across copies:** each server copy keeps apps for 30 s and public keys for 60 s. A change is
  announced to the other copies through Redis right after it is saved, so they drop their copy at once
  (`ClusterCacheEvictionTest.aDeletionAnnouncedByAnotherCopyStopsTheAppAtOnce`); if Redis cannot deliver the
  message, the 30/60-second limits still apply.
- **`orjson` in the MediBot agent** has four known holes (CVE-2026-111182, -111186, -111189 and -120506) and no fixed
  version yet (checked 2026-12-24). The AI libraries bring it in; MediBot never calls it: 0 calls in its whole test
  suite. Only LangSmith tracing would, so leave that off (it would also send the chats to another company). Update as
  soon as a version after 3.13.0 exists.
- **No `Cross-Origin-Embedder-Policy` header** (ZAP, Low). It matters only to pages that share memory between sites;
  ours load nothing but their own files, which the Content-Security-Policy enforces.
- **ID tokens are ES256 only.** OIDC asks providers to offer RS256 as well; we chose one modern algorithm.
- **In local development** cookies are not `Secure` (`COOKIE_SECURE=false`, plain http on localhost); the Helm chart
  sets it to `true`. The `XSRF-TOKEN` cookie is readable by JavaScript on purpose: that is how the double-submit CSRF
  defence works; the session cookie stays `HttpOnly`.

## Keeping this up to date

When a new defence is added, add a row with its test. When a test is renamed, `check_threat_model.py` fails until
this file is fixed.
