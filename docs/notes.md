# Notes

## Week 1 (8–15 Nov 2026): Milestone 1, a real app logs in

- Learned: the order of checks is the security. `/authorize` must trust `client_id` and the exact `redirect_uri` before it ever redirects, and `/token` must authenticate the client before it uses up the one-time code.
- Learned: PKCE, `state` and one-time codes each stop a different attack (stolen code, forged callback, replayed code); the demo client needs all three, and keeps the verifier on its server, not in its cookie.
- Learned: the stamp analogy is real. ES256 private key encrypted with AES-GCM (bound to its `kid`), only public keys at `/jwks.json`, and the app verifies `alg`, `iss`, `aud`, `exp` and `typ` itself.
- Hard: small encoding details. A `state` like `{x}` broke URI templates, Basic credentials must be URL-decoded, and an unset env var reaches Spring as the literal `${...}` text.
- Hard: tooling surprises. Spring Boot 4 brings Jackson 3, Docker Compose `:?` checks every service, and GitHub Desktop stashes open work when switching branches.

## Week 2 (16–22 Nov 2026): a complete OpenID Connect server

- Learned: a standard library is the honest test. Authlib logged in with nothing but the discovery URL; it checks the ID token, the nonce and the RFC 9207 `iss`, so listing a feature in discovery is a promise.
- Learned: an ID token and an access token must never be swappable: `typ: JWT` versus `typ: at+jwt`, and the one shared verifier accepts only the second.
- Learned: refresh tokens are vouchers. Rotation plus reuse detection turns a stolen token into a cancelled family, and the refusal must be a return value: a thrown exception would roll back the revocation.
- Hard: a JWT cannot be cancelled by itself. `/revoke` puts its `jti` on a Redis deny-list until it would expire; access tokens issued before a refresh family was revoked still live up to 15 minutes.
- Hard: details that only real tests catch: `CHAR(64)` versus `varchar` in schema validation, scope order lost in a `Set`, and an empty request body answered in Spring's format instead of OAuth's.
