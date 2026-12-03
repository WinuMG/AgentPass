# ADR 0001: Implement OAuth / OIDC ourselves instead of using Spring Authorization Server

- Status: Accepted
- Date: 2026-11-03 (checked against the code 2026-12-03)

## Context

AgentPass exists to demonstrate a deep understanding of OAuth 2.1, OpenID Connect, Token Exchange and CIBA.
Spring Authorization Server or Keycloak libraries would implement most of that for us.

## Decision

Use Spring Boot only for plumbing (web, configuration, persistence) and Spring Security only for CSRF,
security headers and the Argon2id password encoder. All protocol logic lives in our own packages.
Cryptography is delegated to well-known libraries: Nimbus JOSE + JWT, Yubico java-webauthn-server, java-totp.

## Consequences

- More code to write and test; the OpenID conformance suite is our safety net.
- `spring-security-oauth2-authorization-server` must never be added to `server/pom.xml`.
