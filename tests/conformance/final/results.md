# OpenID Basic OP conformance: final run

- Date: 2026-12-24 14:03 UTC, by `tests/conformance/run_plan.py`
- Suite version: 5.3.4, plan `oidcc-basic-certification-test-plan` (discovery, static clients)
- Modules: 35. FAILED 1, PASSED 21, REVIEW 4, SKIPPED 4, WARNING 5

| Module | Result | Failures and warnings the suite reported |
|---|---|---|
| `oidcc-server` | PASSED |  |
| `oidcc-response-type-missing` | PASSED |  |
| `oidcc-userinfo-get` | PASSED |  |
| `oidcc-userinfo-post-header` | PASSED |  |
| `oidcc-userinfo-post-body` | PASSED |  |
| `oidcc-ensure-request-without-nonce-succeeds-for-code-flow` | FAILED | CheckIfAuthorizationEndpointError: The authorization was expected to succeed, but the server returned an error from the authorization endpoint |
| `oidcc-scope-profile` | WARNING | VerifyScopesReturnedInUserInfoClaims: 'claims' in userinfo doesn't contain all scope items of scope in authorization request(corresponds to scope standard claims) |
| `oidcc-scope-email` | WARNING | EnsureIdTokenDoesNotContainEmailForScopeEmail: Unexpectedly found email in id_token. The conformance suite did not request the 'email' claim is returned in the id_token and hence did not expect the server to include it; as per the spec link for this response_type scope=email is a short hand for 'please give me access to the user's email address in the userinfo response'. Technically returning unrequested claims does not violate the specifications but it could be a bug in the server and may result in user data being exposed in unintended ways if the relying party did not expect the email to be in the id_token, and then uses the id_token to provide proof of the authentication event to other parties. |
| `oidcc-scope-address` | SKIPPED |  |
| `oidcc-scope-phone` | SKIPPED |  |
| `oidcc-scope-all` | SKIPPED |  |
| `oidcc-alternate-happy-flow` | WARNING | EnsureIdTokenDoesNotContainEmailForScopeEmail: Unexpectedly found email in id_token. The conformance suite did not request the 'email' claim is returned in the id_token and hence did not expect the server to include it; as per the spec link for this response_type scope=email is a short hand for 'please give me access to the user's email address in the userinfo response'. Technically returning unrequested claims does not violate the specifications but it could be a bug in the server and may result in user data being exposed in unintended ways if the relying party did not expect the email to be in the id_token, and then uses the id_token to provide proof of the authentication event to other parties. |
| `oidcc-display-page` | PASSED |  |
| `oidcc-display-popup` | PASSED |  |
| `oidcc-prompt-login` | REVIEW |  |
| `oidcc-prompt-none-not-logged-in` | PASSED |  |
| `oidcc-prompt-none-logged-in` | PASSED |  |
| `oidcc-max-age-1` | REVIEW |  |
| `oidcc-max-age-10000` | PASSED |  |
| `oidcc-ensure-request-with-unknown-parameter-succeeds` | PASSED |  |
| `oidcc-id-token-hint` | PASSED |  |
| `oidcc-login-hint` | PASSED |  |
| `oidcc-ui-locales` | PASSED |  |
| `oidcc-claims-locales` | PASSED |  |
| `oidcc-ensure-request-with-acr-values-succeeds` | WARNING | ValidateIdTokenACRClaimAgainstAcrValuesRequest: An acr value was requested using acr_values, so the server 'SHOULD' return an acr claim, but it did not. |
| `oidcc-codereuse` | PASSED |  |
| `oidcc-codereuse-30seconds` | PASSED |  |
| `oidcc-ensure-registered-redirect-uri` | REVIEW |  |
| `oidcc-ensure-post-request-succeeds` | PASSED |  |
| `oidcc-server-client-secret-post` | PASSED |  |
| `oidcc-unsigned-request-object-supported-correctly-or-rejected-as-unsupported` | SKIPPED |  |
| `oidcc-claims-essential` | WARNING | EnsureUserInfoContainsName: name not found in userinfo |
| `oidcc-ensure-request-object-with-redirect-uri` | REVIEW |  |
| `oidcc-refresh-token` | PASSED |  |
| `oidcc-ensure-request-with-valid-pkce-succeeds` | PASSED |  |
