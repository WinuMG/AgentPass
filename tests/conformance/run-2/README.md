# Conformance run 2 (Day 50)

Run 2 of the Basic plan, after the Day 50 fixes below. The set-up and the steps are in
[../README.md](../README.md); only the differences are listed here. Save the results in this folder:
`results.md` (date, suite version, counts, one row per module), `issues.md` (one per root cause still failing), and
the exported logs in `raw/` (git-ignored: they contain secrets and tokens).

**Check that it worked:** the number of failures is clearly lower than in run 1. Run 1's results were never written
down (Day 22 was not finished), so record run 2's counts as the baseline in `results.md`, and note which of the
modules below now pass.

## Differences from run 1

- **Port.** Port 8090 is taken on this computer (another project). Run AgentPass on **8091** and give the proxy the
  same port:

  ```powershell
  $env:AGENTPASS_PORT = '8091'
  docker compose -f tests/conformance/tls-proxy/compose.yml up -d
  # in start-agentpass.ps1: $env:PORT = '8091'; AGENTPASS_WEBAUTHN_ORIGINS = 'http://localhost:8091'
  ```

- **Plan configuration:** [`config.example.json`](config.example.json). It uses the HTTPS discovery URL
  (`https://host.docker.internal:9443/...`); run 1's file still had the old `http://...:8090`.
- **A fresh jar:** `cd server; .\mvnw.cmd package -DskipTests` after pulling these changes.

## What changed since run 1 (Day 50)

| Module(s) | Before | Now |
|---|---|---|
| `oidcc-prompt-login` | An existing session gave a code at once | `prompt=login` sends the user to log in again; the new login then gives the code (upload a screenshot of the login page) |
| `oidcc-prompt-none-not-logged-in` | A logged-out user was sent to the login page | Redirect to the app with `error=login_required`, `state` and `iss` |
| `oidcc-prompt-none-logged-in` | Worked only by chance | Code at once with no page; `consent_required` if not allowed yet |
| `oidcc-max-age-1`, `oidcc-max-age-10000` | `max_age` was ignored | A login older than `max_age` must be done again; `auth_time` is in every ID token |
| `oidcc-unsigned-request-object-supported-correctly-or-rejected-as-unsupported`, `oidcc-ensure-request-object-with-redirect-uri` | `request` was silently ignored | `request_not_supported` (and `request_uri_not_supported`); discovery says `request_parameter_supported: false` and `request_uri_parameter_supported: false` |
| `oidcc-response-type-missing` | `unsupported_response_type` | `invalid_request`, with `state` (upload a screenshot of the app's error) |
| (any module that posts to `/authorize`) | 403 (no `POST /authorize`) | The same as `GET` |
| Discovery checks | | Also `prompt_values_supported` and `claims_parameter_supported: false` |

Already right before Day 50, and checked by tests: error redirects carry `state` and `iss`; `/userinfo` takes `GET`
and `POST` (token in the header or the form); `/token` answers carry `Cache-Control: no-store` and
`Pragma: no-cache`, including errors Spring raises before the endpoint runs.

## Known, still open (expected to show as failures or warnings)

- **`id_token_hint`** (`oidcc-id-token-hint`) is not read yet.
- **ID tokens are ES256 only.** OIDC Discovery asks that RS256 is offered too; the suite may warn about it.
- **The `profile`, `address` and `phone` scopes** give no claims (`oidcc-scope-*`): AgentPass stores no name,
  address or phone number.
- **Clients without PKCE** must send `openid` and a `nonce` (by design, see ../README.md, "Known, by design").
