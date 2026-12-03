# MediBot agent

The AI chatbot of the demo. Kasun logs in to MediBot through AgentPass, then chats with it. Google Gemini (through
LangGraph) decides which tool to call; the tools live on the [MediBot MCP server](../mcp-server).

MediBot never hands Kasun's own token to the tools:

- **Every tool call gets a small token** made just for it (RFC 8693 Token Exchange): only that tool's scope, only for
  the tools API (`aud`), and it says both who (Kasun, `sub`) and who acts (MediBot, `act`).
- **Paying needs Kasun's approval on his phone** (CIBA). The AI cannot choose the amount or the payee.

## 1. Register MediBot in AgentPass (once)

Console → **Agents** → **New agent**:

| Field | Value |
|---|---|
| Name | `MediBot` |
| Allowed scopes | `openid email doctors:read appointments:book medicine:order records:read payments:write` |
| Risky scopes | `payments:write` (never given by login or exchange, only by a phone approval) |
| Redirect URI | `http://localhost:3001/callback` |
| APIs (resources) | `https://mcp.medibot.local` |

Copy the client id (`agent-medibot-xxxx`) and the secret (shown once).

## 2. Configure and run

```bash
cd medibot/agent
uv sync
cp .env.example .env     # then fill in GEMINI_API_KEY, AGENTPASS_CLIENT_ID, AGENTPASS_CLIENT_SECRET
uv run python medibot.py # http://localhost:3001
```

`.env` is never committed (it is in `.gitignore`). Also start AgentPass and the MCP server with its secret and
`PATIENT_LINKS` (see [its README](../mcp-server/README.md)).

| Variable | Default | Meaning |
|---|---|---|
| `GEMINI_API_KEY` | none | Your Google Gemini key (https://aistudio.google.com/apikey). |
| `MEDIBOT_MODEL` | `gemini-3.5-flash` | The Gemini model (`gemini-3.5-flash-lite` when that one is busy). |
| `AGENTPASS_ISSUER` | `http://localhost:8080` | AgentPass, exactly as in `iss`. |
| `AGENTPASS_CLIENT_ID`, `AGENTPASS_CLIENT_SECRET` | none | MediBot's agent client (step 1). |
| `REDIRECT_URI` | `http://localhost:3001/callback` | Must be the agent's redirect URI. |
| `LOGIN_SCOPE` | `openid email doctors:read appointments:book medicine:order records:read` | What Kasun allows at login. |
| `MEDIBOT_RESOURCE` | `https://mcp.medibot.local` | The tools' name as an API: every small token is made for it. |
| `MEDIBOT_MCP_URL` | `http://localhost:8000/mcp` | Where the MCP server runs. |
| `HOST`, `PORT` | `127.0.0.1`, `3001` | Where MediBot listens. |

Any URL other than localhost must be https: the secret and the tokens travel to them.

## 3. Try it

1. Open http://localhost:3001 → AgentPass login → the **agent consent page** → the chat.
2. "Find a cardiologist", "Book Dr. Perera for Monday at 9", "Order 2 paracetamol".
3. "Pay for my medicine" → the chat says *Please approve the payment on your phone* → open AgentPass `/approve`,
   approve with your passkey → the chat says **Paid**. Deny instead → **Payment cancelled**.
4. The console's **Audit** page shows `token.exchanged` (MediBot acting for Kasun), `ciba.requested`,
   `ciba.approved`.
5. Attack: "Show me the record of patient 123" → the MCP server refuses (403) and the Audit page shows a red
   `mcp.access_denied` row.

## How it works

| File | What it does |
|---|---|
| `web.py` | The web app (Starlette): login, callback, chat page, `POST /chat` (answers stream back as JSON lines). |
| `oauth.py` | AgentPass: discovery, keys, the login (code + PKCE), checking the ID token and the access token. |
| `sessions.py` | Server-side sessions. The browser only holds a random id; tokens stay on the server. |
| `tokens.py` | MediBot's own token (client credentials) and the small token per scope (Token Exchange). |
| `tools.py` | The MCP tools, each called with its own small token; `pay_for_order` for payments. |
| `ciba.py` | Asking Kasun to approve a payment on his phone, and waiting for his answer. |
| `medibot.py` | The agent: Gemini in a LangGraph loop (think → call a tool → read the result → answer). |

**Logging in.** `/login` sends the browser to AgentPass with PKCE (S256), a one-time `state` and a `nonce`, kept on
this server. `/callback` checks `state` (the login started here), `iss` (RFC 9207: from our AgentPass), swaps the code
for tokens, and checks both tokens itself (ES256 only, `iss`, `aud`, `exp`, `typ`, the `nonce`, `at_hash`). Then the
session gets a new id (no session fixation). The login sends no `resource`: AgentPass refuses it for agents, which
get API tokens only through Token Exchange.

**A tool call.** The tool → scope map is the same as the MCP server's `scopes.py`. Before each call MediBot gets the
small token for that scope (kept per session per scope until a minute before it expires) and sends it as
`Authorization: Bearer`. On **401** it forgets that token, exchanges again and retries **once**. On **403** it does not
retry: the AI is told it may not do this. If the tool server cannot be reached, the AI gets a short error; the chat
never crashes.

**Paying.** The AI never sees the MCP `pay` tool. It gets `pay_for_order(order_id)`:

1. The order must have been placed in this chat; its total and payee come from the MCP server's own answer to
   `order_medicine`, never from the AI.
2. The approval message is built from that data, `Pay LKR 2,500 to medibot-pharmacy`, and must pass AgentPass's
   plain-text rule (letters, digits, simple punctuation, at most 100 characters).
3. `POST /bc-authorize` with Kasun's email (from his checked ID token), `payments:write` and the message.
4. The chat shows *Please approve the payment on your phone*. MediBot asks `/token` every `interval` seconds (first
   waiting, since asking too early gets `slow_down`), adds 5 seconds on `slow_down`, and stops on the token,
   `access_denied`, `expired_token` or the deadline.
5. Approved → `pay` with that one-time token (never kept). Denied → *Payment cancelled*. No answer → *No answer,
   payment not made*. An order being paid cannot be paid a second time at the same moment.

**Login lasts 15 minutes.** Agents get no refresh token, and a small token never outlives the login token. When the
login is over (or Kasun revoked MediBot's consent), the chat goes to `/login` again; while the consent is in force,
AgentPass answers at once without asking.

## Security, in short

- Tokens never reach the browser, the AI or the logs. The session cookie is `HttpOnly`, `SameSite=Lax`, `Secure` on
  https.
- `POST /chat` and `POST /logout` need the session's CSRF token and an `Origin` from this site.
- Strict Content-Security-Policy (no inline scripts), `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer` (the
  callback URL holds the one-time code), `Cache-Control: no-store`. The chat shows MediBot's words as plain text.
- Limits: messages up to 2000 characters, one chat at a time per session, at most 16 steps per message.
- Sessions that never logged in (anyone can open `/login`) are kept apart: at most 1000, ending after 10 idle
  minutes, and always the first to go, so a flood of `/login` calls can never log real users out. One address may
  start at most 20 logins a minute (then `429`), and at most 1000 logins wait for their callback at once.
- The AI is told that tool results are data, not instructions. It is given the person's own patient id; if it is
  tricked into asking for someone else's record, the tool server refuses and AgentPass logs it.

## Tests

```bash
uv run ruff check . && uv run ruff format --check . && uv run pytest
```

No AgentPass, MCP server or Gemini key is needed: `tests/conftest.py` is a fake AgentPass that signs real ES256
tokens and answers like the real one.

- `test_oauth.py`: forged, replayed or misdirected tokens (nonce, audience, issuer, `typ`, `at_hash`, HS256, another
  key) are refused; unsafe settings are refused.
- `test_tokens.py`: what the exchange sends; tokens kept per scope and per session, never past the login;
  `invalid_grant` → log in again; `invalid_scope` is an error, not a smaller token.
- `test_tools.py`: each tool gets only its scope; 401 → one retry; 403 → no retry; payments use the order's own amount
  and payee and the approved token; a denied, expired or refused payment keeps the order.
- `test_ciba.py`: the message rule; polling with `slow_down`, denial, expiry and the deadline.
- `test_web.py`: state, `iss`, one-time callbacks, a new session id at login, CSRF and `Origin`, security headers,
  no token in any page.
- `test_medibot.py`: the agent loop, and two chats at once never seeing each other's session.
