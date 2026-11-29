# MediBot MCP server

The "tool shop" for the MediBot demo: an [MCP](https://modelcontextprotocol.io) server (MCP Python SDK 2,
Streamable HTTP at `/mcp`) whose tools are protected by AgentPass access tokens. It accepts tokens; it never makes
them.

```bash
uv sync
uv run python server.py          # http://localhost:8000/mcp
uv run ruff check . && uv run pytest
```

## Settings (environment variables)

| Variable | Default | Meaning |
|---|---|---|
| `RESOURCE` | `https://mcp.medibot.local` | This server's name as an API. Tokens must have it in `aud`. It is the `resource` agents are registered with in AgentPass (`agentpass.resources`). |
| `AUTHORIZATION_SERVER` | `http://localhost:8080` | AgentPass's issuer, exactly as in `iss`. |
| `PUBLIC_URL` | `http://localhost:8000` | Where this server really is; the 401 points clients to `PUBLIC_URL/.well-known/oauth-protected-resource`. In production it equals `RESOURCE`. |
| `JWKS_URL` | `AUTHORIZATION_SERVER/jwks.json` | AgentPass's public keys. |
| `HOST`, `PORT` | `127.0.0.1`, `8000` | Where to listen. |

## How a request is checked

1. **No token, or a bad one:** `401` with
   `WWW-Authenticate: Bearer error="invalid_token", resource_metadata="<PUBLIC_URL>/.well-known/oauth-protected-resource"`.
   That page (RFC 9728) names AgentPass as the authorization server and lists the scopes.
2. **The token** (`auth.py`) must be:
   - a JWT signed with **ES256** by an AgentPass key. Only ES256 is accepted, so `alg: none` and HS256 tricks fail;
   - `typ: at+jwt` (an ID token is not an access token);
   - `iss` = `AUTHORIZATION_SERVER` and **`aud` = `RESOURCE`**: a token for any other API is refused;
   - not expired (30 s clock tolerance), with `sub`, `scope`, `client_id` and `jti`.

   Keys are cached. An unknown key id downloads them at most once a minute. If AgentPass can't be reached, tokens
   are refused rather than let in.
3. **Each tool's scope** (`gate.py`, then again inside the tool): `search_doctors` needs `doctors:read`,
   `book_appointment` needs `appointments:book`. A missing scope gives `403` with `error="insufficient_scope",
   scope="appointments:book"`, so the client knows exactly what to ask the user for.
4. **Who:** tools use `sub` (the person) and `act.sub` (the AI agent acting for them). A program's own token
   (`sub` = `client_id`) can't book for anyone.

Tokens are checked locally, so a revoked token keeps working here until it expires (at most 15 minutes). The `pay`
tool will ask AgentPass (`/introspect`) for every payment.

## Tools

| Tool | Scope | What it does |
|---|---|---|
| `search_doctors(specialty?, date?)` | `doctors:read` | Doctors (made-up data in `data.py`), with free times on a date (YYYY-MM-DD). |
| `book_appointment(doctor_id, date_time)` | `appointments:book` | Books a free slot within 90 days for the token's person; records the agent as `booked_by`. Times are Sri Lanka time unless an offset is given. |
| `order_medicine`, `pay`, `get_patient_record` | `medicine:order`, `payments:write`, `records:read` | Next days of the plan. |

Data is in memory and resets on restart.
