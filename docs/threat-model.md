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
- [x] Only a trusted API can write to the audit log from outside, only `mcp.access_denied`, always as denied
  (`AuditEventsControllerTest`)
- [x] The audit log cannot be changed or emptied, and never holds a token, secret or code
  (`AuditTrailTest.theLogCannotBeChangedOrEmptied`, `AuditTrailTest.theWholeStoryIsInTheLogAndNoSecretEverIs`)

Known gap: revoking a refresh token family (through `/revoke` or reuse detection) does not deny-list the access
tokens already issued from it, because their `jti` is not recorded. They stay valid for at most 15 minutes.

Known gap: anyone can register an app (rate limited per IP). Its name is unchecked, so the consent page warns
that it registered itself and shows where the user will be sent back. Old unused self-registered apps are not yet
cleaned up automatically.

Known gap: the audit log records the address of the connection. Behind a reverse proxy that is the proxy's address
until `X-Forwarded-For` is trusted from that proxy only (planned with the deployment work).

Known gap: a CIBA payment token says "one approved payment for this user, agent and API", not which amount. The
MediBot tool server checks the payment against the order, but cannot check the order against the message the user
approved. Binding the amount and payee into the token (RFC 9396 `authorization_details`) is planned.
