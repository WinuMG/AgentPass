# Threat model (STRIDE)

| Threat | Example in AgentPass | Mitigation |
|---|---|---|
| Spoofing | An attacker pretends to be a user or an agent | Passkeys, TOTP, client authentication, PKCE |
| Tampering | Someone edits a token to add `payments:write` | Signed JWTs; verify signature; reject `alg: none`; pin allowed algorithms |
| Repudiation | "The agent did it, not me!" | Append-only audit log with user, agent, time and IP (DB trigger blocks UPDATE/DELETE) |
| Information disclosure | Tokens leak through logs or URLs | Never log tokens; short expiry; HTTPS; hash or encrypt secrets at rest |
| Denial of service | Flooding `/token` | Rate limiting in Redis; request timeouts; size limits |
| Elevation of privilege | An agent asks for more than allowed | Scope intersection rule; audience binding; CIBA for risky scopes |

## Security test checklist

- [ ] A login code cannot be used twice, or after 60 seconds
- [x] Wrong `code_verifier` is rejected (`PkceTest`)
- [ ] A `redirect_uri` that is not an exact match is rejected
- [ ] A token with `alg: none` or a changed payload is rejected
- [ ] A reused refresh token revokes the whole family
- [ ] An agent asking for scopes the user did not consent to is rejected
- [ ] A token for one audience is rejected by a different resource server
- [ ] Too many login attempts are rate limited
