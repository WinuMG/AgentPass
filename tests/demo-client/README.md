# Demo client

A tiny "customer" web app that logs in through AgentPass exactly like a real website would, then checks every
token itself. Only the issuer is configured: all endpoints come from `/.well-known/openid-configuration`.

1. `/` reads the discovery document (its `issuer` must equal the configured one), makes a PKCE `code_verifier` +
   S256 challenge, a random `state` and `nonce`, and redirects to the discovered `authorization_endpoint`.
   The verifier and nonce stay on this server (keyed by `state`); the browser cookie carries only the `state`.
2. `/callback` checks the `state` (one use, 5-minute limit) and swaps the code at `token_endpoint` with the client
   secret and the verifier. Then it verifies, with the keys from `jwks_uri`:
   - the access token: ES256, `iss`, `aud`, `exp`, `typ: at+jwt`;
   - the ID token: ES256, `iss`, `aud`, `exp`, `typ: JWT`, the `nonce` it sent, and `at_hash`;
   - `/userinfo` (called with the access token as a bearer token): same `sub` as both tokens.
   It shows "Signature valid", the user id, the email, and all claims.

```bash
# AgentPass must run with the dev profile (it registers test-app / test-secret):
#   cd server && mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=dev"   (AGENTPASS_MASTER_KEY set)
cd tests/demo-client
uv sync
uv run app.py            # http://localhost:3000, must be port 3000: test-app's registered redirect URI
uv run pytest            # unit tests, no server needed
```

Settings (environment variables): `AGENTPASS_ISSUER` (default `http://localhost:8080`), `CLIENT_ID`,
`CLIENT_SECRET`, `REDIRECT_URI`, `SCOPE` (default `openid profile email`), `PORT`, `FLASK_SECRET_KEY` (random per
start by default, so a restart forgets logins in progress).

This is a test tool: it uses the public dev secret and shows token claims on the page. Do not deploy it.
