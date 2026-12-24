# Acceptance checklist

The list from section 8 of the work plan, with the proof for each item. State of 24 December 2026. "Journey" is a numbered test in
[`tests/browser`](../tests/browser/test_journeys.py), which uses the running system in a real Chrome. More detail for each
requirement: [final audit, 02](final-audit/02-requirements-traceability.md).

## Requirements

| | Requirement | Proof |
|---|---|---|
| ✅ | FR-01 Sign up and log in with email and password | `SignupTest`, `LoginTest`, journey 1 |
| ✅ | FR-02 Authorization Code flow with PKCE | `AuthorizeFlowTest`, `TokenEndpointTest`, journey 9 |
| ✅ | FR-03 Signed access, ID and refresh tokens | `OidcFlowTest`, `AccessTokenVerifierTest` |
| ✅ | FR-04 JWKS and discovery | `ServerMetadataTest`, conformance run |
| ✅ | FR-05 Refresh token rotation and reuse detection | `RefreshTokenTest`, journey 9 |
| ✅ | FR-06 Client Credentials | `ClientCredentialsTest` |
| ✅ | FR-07 Passkeys | `PasskeyFlowTest`, journey 3 |
| ✅ | FR-08 2-step login | `TotpFlowTest`, journey 4 |
| ✅ | FR-09 Admin console | `AdminApiTest`, 79 console tests, journeys 5 to 8 and 16 to 18 |
| ✅ | FR-10 Agents with owner, scopes and end date | `AdminAgentApiTest`, journey 8 |
| ✅ | FR-11 Consent for agents, revocable | `ConsentRevocationTest`, journeys 11 and 15 |
| ✅ | FR-12 Token Exchange | `TokenExchangeTest` |
| ✅ | FR-13 Approval of risky actions (CIBA) | `CibaFlowTest`, `tests/e2e` |
| ✅ | FR-14 MCP authorization | `RegistrationTest`, `ResourceIndicatorTest`, tool server tests |
| ✅ | FR-15 Audit log | `AuditTrailTest`, `AuditEventsControllerTest`, journey 16 |
| ✅ | FR-16 Revoke and introspect | `RevocationAndIntrospectionTest` |
| ✅ | FR-17 Signing key rotation | `KeyRotationTest`, journey 19 |
| — | FR-18 Social login | Not built. Optional ("Could") |

## Quality targets

| | Target | Proof |
|---|---|---|
| ❌ | 3,000+ requests a second, p99 under 20 ms | 2,985 a second, p99 **164 ms** on one laptop: missed. [Results](../tests/k6/RESULTS.md) |
| ✅ | Security: RFC 9700, no secrets in logs, secrets hashed or encrypted | [07](final-audit/07-security-audit.md), [threat model](threat-model.md) |
| ⚠️ | OpenID Basic OP conformance | 35 modules: 21 passed, 5 warnings, 4 skipped, 4 for a person to confirm, **1 failed on purpose**. [Results](final-audit/09-testing-results.md#openid-conformance) |
| ✅ | Several copies behind a load balancer | `tests/e2e/test_parallel_requests.py` against two copies |
| ⚠️ | Traces and a Grafana dashboard | The dashboard works ([picture](images/grafana.png)). Traces were not tried again in this audit |
| ⚠️ | One-command Docker Compose; Helm chart | Compose works. The chart was checked but **not installed on a cluster** |
| ⚠️ | 70%+ coverage; CI with tests and linter | 94% of all lines. The new CI jobs have not run on GitHub yet |

## Handover package

| | Item | Where, or what is missing |
|---|---|---|
| ⬜ | Repository link, `v1.0.0` tag, green CI badge | **Open:** commit, push, wait for CI, then tag |
| ✅ | Works from a clone with Docker Compose | [README](../README.md#quick-start). Tried in a second folder, not on another computer |
| ⬜ | 3-minute demo video | **Open:** record it with a phone, then put the link at the top of the README |
| ✅ | README: diagram, quick start, results | [README](../README.md) |
| ✅ | Admin guide, API reference, deployment guide | [user guide](user-guide.md), [API](api-reference.md), [deployment](deployment-guide.md) |
| ✅ | Threat model and decision records | [threat model](threat-model.md), [ADRs](adr) |
| ✅ | Conformance and k6 results | [`tests/conformance/final`](../tests/conformance/final/results.md), [`tests/k6/RESULTS.md`](../tests/k6/RESULTS.md) |
| ✅ | Demo accounts, seed script, limitations | [`scripts/seed_demo.py`](../scripts/seed_demo.py), [limitations](known-limitations.md) |
| ⬜ | Client feedback written down | On handover day |
