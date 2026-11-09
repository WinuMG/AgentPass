# Notes

## Week 1 (8–15 Nov 2026): Milestone 1, a real app logs in

- Learned: the order of checks is the security. `/authorize` must trust `client_id` and the exact `redirect_uri` before it ever redirects, and `/token` must authenticate the client before it uses up the one-time code.
- Learned: PKCE, `state` and one-time codes each stop a different attack (stolen code, forged callback, replayed code); the demo client needs all three, and keeps the verifier on its server, not in its cookie.
- Learned: the stamp analogy is real. ES256 private key encrypted with AES-GCM (bound to its `kid`), only public keys at `/jwks.json`, and the app verifies `alg`, `iss`, `aud`, `exp` and `typ` itself.
- Hard: small encoding details. A `state` like `{x}` broke URI templates, Basic credentials must be URL-decoded, and an unset env var reaches Spring as the literal `${...}` text.
- Hard: tooling surprises. Spring Boot 4 brings Jackson 3, Docker Compose `:?` checks every service, and GitHub Desktop stashes open work when switching branches.
