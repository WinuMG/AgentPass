# ADR 0002: Use signed JWT access tokens instead of opaque tokens

- Status: Accepted
- Date: 2026-11-03 (updated 2026-12-03 to match what was built)

## Context

Resource servers such as the MediBot MCP server must check tokens on every tool call.

## Decision

Issue JWT access tokens (RFC 9068, `typ: at+jwt`) signed with ES256 keys published at `/jwks.json`. Keep them
short-lived: 15 minutes for a user's own tokens, **5 minutes** for tokens an agent gets for the user (Token Exchange),
and a 5-minute single-use token for one CIBA-approved action. Offer `/introspect` and `/revoke` for clients that need
immediate revocation. Refresh tokens stay opaque (random values, stored only as SHA-256 hashes) and rotate on every
use.

## Consequences

- Resource servers verify tokens locally, so AgentPass is not on the hot path of every API call.
- A leaked token stays valid at such a server until it expires; short lifetimes limit the damage. Where that is not
  enough, AgentPass stops tokens early itself, and APIs that must see it at once ask `/introspect`:
  - a revoked token, a revoked refresh family or a code used twice puts the token ids (`jti`) on a deny-list in
    Redis until they expire (ADR 0004);
  - a revoked consent stops every agent token that names it (`cid`);
  - a deleted app's tokens stop at once;
  - a single-use payment token is active for its first introspection only.
- **Since version 1.1 the MediBot tools ask AgentPass before every action** ([ADR 0007](0007-check-every-tool-call.md)),
  because a suspended agent must stop at once. The signature check stays, as the first check.
- Every token names its key (`kid`). Key rotation keeps old keys published until their tokens expire: a key goes
  `next` (published, not signing) → `active` → `retired` (published, not signing) → deleted, by a daily job or by
  hand (`/admin/api/keys`, README "Signing key rotation").
- Only ES256 is accepted when tokens are checked (no `alg: none`, no HS256 with the public key as secret). ID tokens
  are ES256 only too; OIDC also asks for RS256, which is a documented gap (docs/threat-model.md, "Accepted risks").
