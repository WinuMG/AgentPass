# 04 — Every API call and every endpoint

**Result: FIXED AND VERIFIED.** All 25 calls of the user pages and all 24 of the console go to an endpoint that exists, with the
right method, body and answer. Two endpoints had no button in the console (delete a user, new secret for an agent); both have one
now ([FA-24](11-fixes-and-changelog.md#fa-24), [FA-32](11-fixes-and-changelog.md#fa-32)).

How it was checked: both lists were taken from the code and compared, then the browser journeys ran against the real system and the
server's own request counters showed which endpoints had really been called.

## The same rules everywhere

| | User pages and console | Apps, agents and APIs |
|---|---|---|
| Base address | Same address as the page; nothing is written into the code | `ISSUER`, from the discovery document |
| Who is calling | `AGENTPASS_SESSION` cookie (`HttpOnly`, `SameSite=Lax`, `Secure` behind HTTPS) | Client id and secret, or a bearer token. Never the cookie, except `/authorize` |
| CSRF | Every change needs the `X-XSRF-TOKEN` header. After a 403 the page fetches a new token and tries once more | Not needed: no cookie is used |
| Body | JSON only; a form post, the only kind another site can send, is refused | Form posts, as the standards say; JSON for `/register` and `/audit/events` |
| Errors | RFC 9457: `status`, `code`, `detail`, and `errors` per field | RFC 6749: `error`, `error_description` |
| Other websites (CORS) | Never allowed | Only discovery, `/jwks.json` and `/userinfo`, without cookies |
| Database or Redis down | `503 temporarily_unavailable`, `Retry-After: 5` | the same |
| Anything not in these tables | Refused with 403: `SecurityConfig` ends with "deny everything else". A browser sees our own page, a program JSON | the same |

`401` means "log in", `403` "you may not", `404` "not there, or not yours", `409` "not possible in this state", `429` "too many tries".
A bad field is `400 validation_failed` with the field's name.

## User pages: `/api`

All need a login except those marked (open). All change calls need the CSRF header.

| Endpoint | Used on | Answer | Refusals besides 401 | Data |
|---|---|---|---|---|
| `GET /api/auth/csrf` (open) | every page | 204 and the cookie | | |
| `POST /api/auth/signup` (open) | Sign up | 201 `email` | 400, 409 `email_taken`, 429 | writes `users` |
| `POST /api/auth/login` (open) | Log in | 200 `next` | 401 `invalid_credentials`, 429 | reads `users`; new session |
| `POST /api/auth/mfa/totp` (after the password) | 2-step code | 200 `next` | 401 `invalid_code`, `mfa_expired`, `mfa_restart`, 429 | `totp_secrets.last_used_step` |
| `POST /api/auth/logout` | Account | 204 | | ends the session |
| `POST /api/auth/passkey/login/start`, `/finish` (open) | Log in | 200 options; 200 `next` | 401 `passkey_failed`, 429 | reads and updates `passkeys` |
| `GET /api/account` | Account | 200 | | reads |
| `POST /api/auth/passkey/register/start`, `/finish` | Account | 200 options; 201 | 400, 403 `reauth_required`, 409 `passkey_exists`, `too_many_passkeys` | writes `passkeys` |
| `GET /api/account/passkeys` | Account | 200 list | | reads |
| `DELETE /api/account/passkeys/{id}` | Account | 204 | 404, 409 `last_login_method` | deletes one |
| `POST /api/account/totp/start`, `GET …/qr` | 2-step set-up | 200, picture | 403 `reauth_required`, 404 `no_setup`, 409 | session only, encrypted |
| `POST /api/account/totp/confirm`, `…/disable` | 2-step set-up, Account | 200, 204 | 400 `invalid_code`, `setup_expired`, 409, 429 | writes or deletes `totp_secrets` |
| `GET /api/consent`, `POST /api/consent` | Consent | 200; 200 `redirect` | 400, 404 `no_pending_request`, 409 `consent_changed`, `agent_unavailable` | writes `consents` or `app_consents` |
| `GET /api/account/agents`, `POST …/{id}/revoke` | Connected agents | 200; 204 | 404 | ends a consent |
| `GET /api/approvals`, `/{id}` | Approvals | 200 | 404 | reads Redis |
| `POST /api/auth/passkey/confirm/start`, `/finish` | Approve | 200 options; 204 | 401 `passkey_failed`, 409 `no_passkey`, 429 | Redis, once, 5 minutes |
| `POST /api/approvals/{id}` | Approve, deny | 200 | 400, 403 `passkey_required`, 404, 409 `already_decided`, `no_longer_valid` | Redis, one decision |

## Console: `/admin/api`

All need an admin with a passkey or 2-step login: otherwise `401`, `403 forbidden` or `403 strong_login_required`. Every change is an
audit row that names the admin.

| Endpoint | Used on | Answer | Refusals |
|---|---|---|---|
| `GET /me` | every page | 200 | |
| `GET /users?search&page&size` | Users, owner field, audit filter | 200, at most 100 a page | |
| `POST /users/{id}/disable`, `/enable` | Users | 204 | 404, 409 `self`, `last_admin` |
| `DELETE /users/{id}/totp` | Users | 204 | 404 |
| `DELETE /users/{id}` | Users (new) | 204 | 404, 409 `self`, `last_admin`, `user_in_use` |
| `GET /clients`, `/clients/{id}`, `/clients/options` | Apps | 200, never a secret | 404 |
| `POST /clients`, `PUT /clients/{id}` | New app, Edit app | 201 with the secret once; 200 | 400, 404, 409 `client_exists`, `agent_client` |
| `POST /clients/{id}/secret` | Edit app | 200 with the secret once | 404, 409 `public_client`, `agent_client` |
| `DELETE /clients/{id}` | Apps | 204 | 404, 409 `agent_client` |
| `GET /agents`, `/agents/options` | Agents, New agent | 200, never a secret | |
| `POST /agents` | New agent | 201 with the secret once | 400 |
| `POST /agents/{id}/suspend`, `/activate` | Agents | 204 | 404, 409 `agent_expired`, `agent_revoked` |
| `POST /agents/{id}/secret` | Agents (new) | 200 with the secret once | 404 |
| `DELETE /agents/{id}` | Agents | 204 | 404 |
| `GET /consents`, `POST /consents/{id}/revoke` | Consents | 200; 204 | 404 |
| `GET /audit`, `/audit/options` | Audit log | 200, at most 100 a page | 400 for a filter that does not parse |
| `GET /keys`, `POST /keys/rotate`, `/keys/promote`, `DELETE /keys/{kid}` | no page, on purpose | 200, 201, 200, 204 | 404, 409 |

The four key endpoints have no page because the project owner decided so: keys change by themselves, and a hand on them is an
emergency step that the [README](../../README.md#signing-key-rotation) describes.

There is no "change a user" and no "change an agent" endpoint, by design. An agent's rights are what users agreed to; to change them,
register it again.

## Apps, agents and APIs

Not called by our pages, and not unused: these are the product. Parameters and answers are in the
[API reference](../api-reference.md).

| Endpoint | Called for real by | Tests |
|---|---|---|
| `GET`/`POST /authorize`, `POST /token`, `GET`/`POST /userinfo` | browser journeys, MediBot, demo client, OpenID suite | `AuthorizeFlowTest`, `TokenEndpointTest`, `OidcFlowTest` |
| `/.well-known/openid-configuration`, `/.well-known/oauth-authorization-server`, `/jwks.json` | tool server, demo client, OpenID suite | `ServerMetadataTest`, `OidcFlowTest`, `KeyServiceTest` |
| `POST /bc-authorize` | MediBot, journeys 12 and 13 | `CibaFlowTest` |
| `POST /introspect`, `POST /audit/events` | tool server | `RevocationAndIntrospectionTest`, `AuditEventsControllerTest` |
| `POST /register`, `POST /revoke` | journey 24 | `RegistrationTest`, `RevocationAndIntrospectionTest` |

Tool server: `POST /mcp` and `GET /.well-known/oauth-protected-resource`. MediBot: its own chat page. Health and metrics answer on
another port that is never published.

## Checked and found right

- `SpaPages.ROUTES` (server), `routes.ts` (pages) and `SecurityConfig` name the same pages; two tests keep it so.
- Paging and filters of Users, Consents and Audit are in the address, survive a reload, and are limited on the server.
- An answer that arrives late never overwrites a newer one: each new request cancels the one before.
- No endpoint answers "done" before the change is saved; since [FA-07](11-fixes-and-changelog.md#fa-07) that includes the audit row.
- No `localhost` or other address is written into either app; the two mentions are help texts.
