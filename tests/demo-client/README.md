# Demo client (Milestone 1)

A tiny "customer" web app that logs in through AgentPass exactly like a real website would, then checks the
access token's signature itself.

1. `/` makes a PKCE `code_verifier` + S256 challenge, a random `state` and `nonce`, and redirects to `/authorize`.
   The verifier stays on this server (keyed by `state`); the browser cookie carries only the `state`.
2. `/callback` checks the `state` (one use, 5-minute limit), swaps the code at `/token` with the client secret and
   the verifier, then verifies the token: ES256 signature from `/jwks.json` (`PyJWKClient`), `iss`, `aud`, `exp`,
   and `typ: at+jwt`. It shows "Signature valid" and the user id (`sub`).

```bash
# AgentPass must run with the dev profile (it registers test-app / test-secret):
#   cd server && mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=dev"   (AGENTPASS_MASTER_KEY set)
cd tests/demo-client
uv sync
uv run app.py            # http://localhost:3000, must be port 3000: test-app's registered redirect URI
uv run pytest            # unit tests, no server needed
```

Settings (environment variables): `AGENTPASS_URL` (default `http://localhost:8080`), `AGENTPASS_ISSUER`,
`CLIENT_ID`, `CLIENT_SECRET`, `REDIRECT_URI`, `SCOPE`, `PORT`, `FLASK_SECRET_KEY` (random per start by default,
so a restart forgets logins in progress).

This is a test tool: it uses the public dev secret and shows token claims on the page. Do not deploy it.
