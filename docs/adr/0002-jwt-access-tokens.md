# ADR 0002: Use signed JWT access tokens instead of opaque tokens

- Status: Accepted
- Date: 2026-11-03

## Context

Resource servers such as the MediBot MCP server must check tokens on every tool call.

## Decision

Issue JWT access tokens (RFC 9068) signed with keys published at `/jwks.json`. Keep them short-lived
(15 minutes; delegated agent tokens shorter) and offer `/introspect` and `/revoke` for clients that need
immediate revocation.

## Consequences

- Resource servers verify tokens locally, so AgentPass is not on the hot path of every API call.
- A leaked token stays valid until it expires; short lifetimes limit the damage.
- Key rotation must keep old keys published until their tokens expire (`next`, then `active`, then `retired`).
