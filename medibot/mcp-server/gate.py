"""The door in front of /mcp: no valid token, no entry (401); no scope for the tool, no tool (403).

Runs after the SDK's bearer authentication (which sets scope["user"]), before the MCP SDK sees the request:

- 401 tells the client where to get a token, with WWW-Authenticate: Bearer
  resource_metadata="<PUBLIC_URL>/..." (MCP Authorization; RFC 9728, Section 5.1), plus error="invalid_token"
  when a token was sent but refused.
- 403 names every scope the request's tools need and the token lacks (error="insufficient_scope",
  scope="..."), so the client can ask the user for exactly those (MCP step-up authorization).

The body of a tools/call is read here to find the tool's name, then handed on to the SDK unchanged.
"""

from __future__ import annotations

import json
from collections.abc import Awaitable, Callable, MutableMapping
from typing import Any

from mcp.server.auth.middleware.bearer_auth import AuthenticatedUser

from scopes import TOOL_SCOPES
from settings import Settings

Scope = MutableMapping[str, Any]
Message = MutableMapping[str, Any]
Receive = Callable[[], Awaitable[Message]]
Send = Callable[[Message], Awaitable[None]]
App = Callable[[Scope, Receive, Send], Awaitable[None]]

MAX_BODY_BYTES = 1024 * 1024


class McpGate:
    def __init__(self, app: App, settings: Settings, path: str = "/mcp") -> None:
        self.app = app
        self.settings = settings
        self.path = path

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http" or scope["path"].rstrip("/") != self.path:
            await self.app(scope, receive, send)
            return
        user = scope.get("user")
        if not isinstance(user, AuthenticatedUser):
            sent_token = any(name == b"authorization" for name, _ in scope.get("headers", []))
            await self._refuse(
                send,
                401,
                "invalid_token" if sent_token else None,
                None,
                "A valid AgentPass access token for this server is required",
            )
            return
        if scope["method"] != "POST":
            await self.app(scope, receive, send)
            return

        body = await _read_body(receive)
        if body is None:
            await self._refuse(send, 413, None, None, "The request is too large")
            return
        missing = _missing_scopes(body, set(user.access_token.scopes))
        if missing:
            await self._refuse(
                send,
                403,
                "insufficient_scope",
                missing,
                "This token may not use that tool; it needs: " + " ".join(missing),
            )
            return
        await self.app(scope, _replay(body, receive), send)

    async def _refuse(
        self, send: Send, status: int, error: str | None, scopes: list[str] | None, description: str
    ) -> None:
        parts = []
        if error:
            parts.append(f'error="{error}"')
        if scopes:
            parts.append(f'scope="{" ".join(scopes)}"')
        parts.append(f'resource_metadata="{self.settings.metadata_url}"')
        body = json.dumps({"error": error or "invalid_request", "error_description": description}).encode()
        headers = [(b"content-type", b"application/json"), (b"content-length", str(len(body)).encode())]
        if status in (401, 403):
            headers.append((b"www-authenticate", ("Bearer " + ", ".join(parts)).encode()))
        await send({"type": "http.response.start", "status": status, "headers": headers})
        await send({"type": "http.response.body", "body": body})


async def _read_body(receive: Receive) -> bytes | None:
    """The whole request body, or None when it is larger than MAX_BODY_BYTES."""
    chunks: list[bytes] = []
    size = 0
    while True:
        message = await receive()
        if message["type"] == "http.disconnect":
            break
        chunk = message.get("body", b"")
        size += len(chunk)
        if size > MAX_BODY_BYTES:
            return None
        chunks.append(chunk)
        if not message.get("more_body", False):
            break
    return b"".join(chunks)


def _replay(body: bytes, receive: Receive) -> Receive:
    """A receive() that gives the body read here once, then whatever the client sends next (a disconnect)."""
    sent = False

    async def replay() -> Message:
        nonlocal sent
        if not sent:
            sent = True
            return {"type": "http.request", "body": body, "more_body": False}
        return await receive()

    return replay


def _missing_scopes(body: bytes, granted: set[str]) -> list[str]:
    """The scopes the tools called in this JSON-RPC body need and the token lacks, in a stable order.

    A body that is not JSON is left to the SDK, which answers with a JSON-RPC error. A tool this server does
    not have needs no scope here; the SDK answers that it does not exist."""
    try:
        payload = json.loads(body)
    except ValueError:
        return []
    messages = payload if isinstance(payload, list) else [payload]
    missing: list[str] = []
    for message in messages:
        if not isinstance(message, dict) or message.get("method") != "tools/call":
            continue
        params = message.get("params")
        name = params.get("name") if isinstance(params, dict) else None
        required = TOOL_SCOPES.get(name) if isinstance(name, str) else None
        if required and required not in granted and required not in missing:
            missing.append(required)
    return missing
