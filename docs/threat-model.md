# Threat model (STRIDE)

| Threat | Example in AgentPass | Mitigation |
|---|---|---|
| Spoofing | An attacker pretends to be a user or an agent | Passkeys, TOTP, client authentication, PKCE |
| Tampering | Someone edits a token to add `payments:write` | Signed JWTs; verify signature; reject `alg: none`; pin allowed algorithms |
| Repudiation | "The agent did it, not me!" | Append-only audit log with user, agent, time and IP (DB trigger blocks UPDATE/DELETE/TRUNCATE); refusals are written in their own transaction so a rollback cannot hide them |
| Information disclosure | Tokens leak through logs or URLs | Never log tokens; short expiry; HTTPS; hash or encrypt secrets at rest |
| Denial of service | Flooding `/token` | Rate limiting in Redis; request timeouts; size limits |
| Elevation of privilege | An agent asks for more than allowed | Scope intersection rule; audience binding; CIBA for risky scopes |

## Security test checklist

- [x] A login code cannot be used twice, or after 60 seconds (`TokenEndpointTest`)
- [x] Wrong `code_verifier` is rejected (`PkceTest`, `TokenEndpointTest`)
- [x] A `redirect_uri` that is not an exact match is rejected (`AuthorizeRequestValidatorTest`)
- [x] A token with `alg: none` or a changed payload is rejected (`AccessTokenVerifierTest`)
- [x] A reused refresh token revokes the whole family (`RefreshTokenTest`)
- [x] An agent asking for scopes the user did not consent to is rejected, not trimmed, and logged as denied
  (`TokenExchangeTest.anAgentAskingForAScopeKasunDidNotAllowIsRefusedNotTrimmed`)
- [x] A token for one audience is rejected by a different resource server (`AccessTokenVerifierTest`)
- [x] Too many login attempts are rate limited (`LoginTest`)
- [x] A login code used twice stops everything the first use got (its refresh token family and access token), and
  the attempt is a blocked audit row (`AuthorizationCodeReuseTest`)
- [x] Ending a refresh token family (reuse, `/revoke`, a disabled user) also stops the access tokens issued with it,
  and only once the revocation is committed (`RefreshTokenTest.aReusedTokenAlsoStopsTheAccessTokensOfItsFamilyAtOnce`,
  `RevocationAndIntrospectionTest`, `RefreshFamiliesTest`)
- [x] A deleted app's tokens stop at once, and never work for a new app given the same id
  (`RevocationAndIntrospectionTest.anAppsTokensStopWhenTheAppIsDeletedAndNeverComeBackWithANewAppOfTheSameId`)
- [x] A payment approval names one order, amount and payee; the words the user approves must be exactly those values,
  and the token and `/introspect` carry them (`PaymentDetailsTest`, `CibaFlowTest`)
- [x] A made-up `X-Forwarded-For` cannot pick a new address to escape a per-address limit or forge the audit IP;
  behind a trusted proxy each real client has its own limit (`ClientAddressTest`, `TrustedProxyClientAddressTest`)
- [x] A revoked access token is refused by `/userinfo` and reported inactive by `/introspect`
  (`RevocationAndIntrospectionTest`)
- [x] A risky action needs the user's own approval with their passkey, each time, and its token is collected once
  (`CibaFlowTest.approvedWithAPasskeyTheAgentCollectsOneShortTokenForThatActionOnce`,
  `CibaFlowTest.approvingNeedsAFreshConfirmationWithKasunsOwnPasskeyEachTime`)
- [x] An approval message with HTML, line breaks or invisible characters is refused, never shown
  (`BindingMessagesTest`, `CibaFlowTest.eachBadRequestSaysWhatIsWrong`)
- [x] An agent cannot find out which emails have accounts through CIBA
  (`CibaFlowTest.anUnknownEmailAndAUserWhoNeverAllowedTheAgentGetTheSameAnswer`)
- [x] A payment token works once: the second introspection says inactive
  (`CibaFlowTest.thePaymentTokenIsActiveForItsFirstIntrospectionOnly`)
- [x] A self-registered app cannot get risky scopes, machine grants or a redirect to an http site
  (`RegistrationTest.eachBadRegistrationSaysWhatIsWrong`)
- [x] A loopback redirect may change its port but nothing else (`RedirectUrisTest`)
- [x] A token for one API is refused by another (`ResourceIndicatorTest.aTokenForTheMediBotToolsWorksThereAndNowhereElse`,
  MediBot: `test_auth.py::test_a_token_for_another_api_is_refused`)
- [x] An agent cannot get an API token from the user's login and skip delegation
  (`ResourceIndicatorTest.anAgentCannotSkipDelegationByAskingForTheApiAtLogin`)
- [x] The MCP server refuses tokens that are unsigned, HS256-forged, ID tokens, expired or from another issuer
  (`medibot/mcp-server/tests/test_auth.py`)
- [x] A tool needs its own scope (403 `insufficient_scope`), and a program's own token cannot book for anyone
  (`medibot/mcp-server/tests/test_server.py`)
- [x] The tool server refuses a token whose payload was changed after signing, or that is signed by another key
  (`medibot/mcp-server/tests/test_attacks.py::test_every_forged_or_wrong_token_gets_401`)
- [x] An agent tricked into asking for someone else's record gets 403, and the attempt is a denied row in the audit
  log (`test_attacks.py::test_kasuns_token_asking_for_nimals_record_is_403_and_reported`,
  `AuditEventsControllerTest`)
- [x] A payment approval cannot be used twice, pays only its own person's order with the exact amount and payee, and
  a typo does not use it up (`medibot/mcp-server/tests/test_orders_and_payments.py`)
- [x] An approval pays only the very payment the person saw on the phone: the MediBot agent names it
  (`authorization_details`), AgentPass signs it into the token, and `pay` refuses any other order, amount, payee or
  currency, and a token that names none, before spending the approval
  (`test_orders_and_payments.py::test_an_approval_for_one_order_cannot_pay_another`,
  `test_the_approval_must_name_exactly_this_payment`, `medibot/agent/tests/test_tools.py`)
- [x] Only a trusted API can write to the audit log from outside, only `mcp.access_denied`, always as denied
  (`AuditEventsControllerTest`)
- [x] The audit log cannot be changed or emptied, and never holds a token, secret or code
  (`AuditTrailTest.theLogCannotBeChangedOrEmptied`, `AuditTrailTest.theWholeStoryIsInTheLogAndNoSecretEverIs`)
- [x] The MediBot agent refuses a forged login answer (wrong `state`, wrong `iss`, a reused callback) and forged or
  replayed tokens (wrong nonce, audience, issuer, `typ`, `at_hash`, key or algorithm)
  (`medibot/agent/tests/test_web.py`, `test_oauth.py`)
- [x] The agent's tokens never reach the browser, and its POSTs need the CSRF token and its own `Origin`
  (`test_web.py::test_no_page_ever_shows_a_token`, `test_chat_without_the_csrf_token_is_refused`,
  `test_chat_from_another_site_is_refused`)
- [x] Each tool call carries a token with only that tool's scope; the user's own login token is never sent to a tool
  (`test_tools.py::test_each_tool_gets_a_token_with_only_its_own_scope`)
- [x] The AI cannot choose what is paid: amount and payee come from the tool server's order, the approval message is
  built from them, and the raw `pay` tool is hidden from the AI
  (`test_tools.py::test_paying_uses_the_orders_amount_and_payee_and_the_approved_token`,
  `test_the_ai_cannot_call_pay_directly`, `test_an_order_not_placed_in_this_chat_is_not_paid`)
- [x] Two chats running at once never see each other's session or tokens
  (`test_medibot.py::test_two_chats_at_once_each_see_their_own_session_inside_tools`)
- [x] A flood of MediBot `/login` calls cannot log real users out or grow memory without end: sessions that never
  logged in are capped and evicted first, pending logins are capped, and one address may start 20 logins a minute
  (`medibot/agent/tests/test_sessions.py`, `test_web.py::test_too_many_login_starts_from_one_address_are_slowed_down`)
- [x] The whole MediBot story holds end to end against the running services, the trick request ("show Nimal's
  records") included: 403 from the tool server and a denied row in the audit log (`tests/e2e/test_medibot_story.py`)
- [x] The `e2e` profile, which lets an approval skip the passkey, cannot run with an issuer that is not this computer
  (`localhost` / `127.0.0.1`), warns at startup, and audits each such approval as `method: "none (e2e profile)"`;
  without the profile the passkey is still required (`E2eProfileTest`, `CibaFlowTest`)
- [x] `prompt=login` and `max_age` force a new login, but only once per request (no login loop); `prompt=none` never
  shows a page; a request object is refused, not silently ignored (`AuthorizePromptTest`,
  `AuthorizeRequestValidatorTest`)
- [x] `POST /authorize` needs no CSRF token by design: it can do exactly what a link with the same parameters does,
  and a posted request comes back after login unchanged (`AuthorizePromptTest`)

Known gap: anyone can register an app (rate limited per IP). Its name is unchecked, so the consent page warns
that it registered itself and shows where the user will be sent back. Old unused self-registered apps are not yet
cleaned up automatically.

Known gap: APIs that check JWTs only locally (by signature) still accept a revoked, deleted-app or revoked-family
access token until it expires (at most 15 minutes). Every AgentPass endpoint and `/introspect` refuse it at once;
APIs that do something sensitive must call `/introspect`. The MediBot tool server does so for `pay` always, and for
any tool listed in `INTROSPECT_TOOLS` (then a revoked token is refused at once:
`test_freshness.py::test_a_revoked_consent_stops_a_listed_tool_at_once`, also proven live on 2 Dec 2026).

Known gap: the AI can be talked into doing something the user did not ask for (prompt injection), within the scopes
the user allowed: for example booking a slot. Every tool is limited to the user's own data and scopes, payments need
a fresh approval on the phone, and the model is told that tool results are data, not instructions; this narrows the
harm but cannot remove it.

Known gap: MediBot's sessions, chats and token cache live in memory: a restart logs everyone out, and one process
cannot be scaled to several. Fine for the demo; a shared store (e.g. Redis, tokens encrypted) would be needed beyond.
