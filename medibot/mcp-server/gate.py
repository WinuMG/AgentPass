"""The door in front of /mcp: no valid token, no entry (401); a call the token may not make, no tool (403).

Runs after the SDK's bearer authentication (which sets scope["user"]), before the MCP SDK sees the request:

- 401 tells the client where to get a token, with WWW-Authenticate: Bearer
  resource_metadata="<PUBLIC_URL>/..." (MCP Authorization; RFC 9728, Section 5.1), plus error="invalid_token"
  when a token was sent but refused.
- 403 for every call policy.check_call refuses. A missing scope names every scope the request's tools need and
  the token lacks (error="insufficient_scope", scope="..."), so the client can ask the user for exactly those
  (MCP step-up authorization). Any other rule ("You can only see your own record") is error="access_denied": a
  new token would not help.

Every 403 is logged here and reported to AgentPass (agentpass_api.py) after the answer has been sent, so a
slow or unreachable AgentPass never delays or changes it. The body of a tools/call is read here to find the
tool and its arguments, then handed on to the SDK unchanged.

An Idempotency-Key header is kept for the tools (idempotency_key): the same key from the same person never
places a second order, so a client that got no answer can safely ask again.
"""

from __future__ import annotations

import json
import logging
import re
from collections.abc import Awaitable, Callable, MutableMapping
from contextvars import ContextVar
from typing import Any

from mcp.server.auth.middleware.bearer_auth import AuthenticatedUser
from mcp.server.auth.provider import AccessToken

from agentpass_api import report_quietly
from policy import Denied, check_call
from settings import Settings

LOG = logging.getLogger("medibot.calls")

Scope = MutableMapping[str, Any]
Message = MutableMapping[str, Any]
Receive = Callable[[], Awaitable[Message]]
Send = Callable[[Message], Awaitable[None]]
App = Callable[[Scope, Receive, Send], Awaitable[None]]

MAX_BODY_BYTES = 1024 * 1024
MAX_REPORTS_PER_REQUEST = 5
IDEMPOTENCY_KEY = re.compile(r"[A-Za-z0-9_-]{16,128}")

idempotency_key: ContextVar[str | None] = ContextVar("idempotency_key", default=None)


class McpGate:
    def __init__(self, app: App, settings: Settings, api: Any, path: str = "/mcp") -> None:
        self.app = app
        self.settings = settings
        self.api = api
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
        token = user.access_token
        denials = _denials(body, token)
        if not denials:
            keys = [value for name, value in scope.get("headers", []) if name == b"idempotency-key"]
            key = keys[0].decode("latin-1") if keys else None
            if len(keys) > 1 or (key is not None and not IDEMPOTENCY_KEY.fullmatch(key)):
                await self._refuse(
                    send, 400, None, None, "Idempotency-Key must be one key of 16-128 letters, digits, _ or -"
                )
                return
            kept = idempotency_key.set(key)
            try:
                await self.app(scope, _replay(body, receive), send)
            finally:
                idempotency_key.reset(kept)
            return

        missing = list(dict.fromkeys(denied.scope for _, denied in denials if denied.scope))
        if missing:
            await self._refuse(
                send,
                403,
                "insufficient_scope",
                missing,
                "This token may not use that tool; it needs: " + " ".join(missing),
            )
        else:
            await self._refuse(send, 403, "access_denied", None, denials[0][1].message)
        # One report per different refusal, and a few at most: a batch of 1000 calls is not 1000 rows.
        unique = {(tool, denied.reason): (tool, denied) for tool, denied in denials}
        for tool, denied in list(unique.values())[:MAX_REPORTS_PER_REQUEST]:
            LOG.info(
                "tool=%r sub=%r act=%r outcome=denied reason=%s (gate)",
                tool,
                token.subject,
                _actor(token),
                denied.reason,
            )
            await report_quietly(self.api, token, tool, denied.reason, denied.scope)

    async def _refuse(
        self, send: Send, status: int, error: str | None, scopes: list[str] | None, description: str
    ) -> None:
        body = json.dumps({"error": error or "invalid_request", "error_description": description}).encode()
        headers = [(b"content-type", b"application/json"), (b"content-length", str(len(body)).encode())]
        # A Bearer challenge only where another token would help: none, a refused one, or one lacking a scope.
        if status == 401 or error == "insufficient_scope":
            parts = []
            if error:
                parts.append(f'error="{error}"')
            if scopes:
                parts.append(f'scope="{" ".join(scopes)}"')
            parts.append(f'resource_metadata="{self.settings.metadata_url}"')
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


def _denials(body: bytes, token: AccessToken) -> list[tuple[str, Denied]]:
    """Every tools/call in this JSON-RPC body (one message or a batch) that the token may not make.

    A body that is not JSON is left to the SDK, which answers with a JSON-RPC error."""
    try:
        payload = json.loads(body)
    except ValueError:
        return []
    messages = payload if isinstance(payload, list) else [payload]
    denials: list[tuple[str, Denied]] = []
    for message in messages:
        if not isinstance(message, dict) or message.get("method") != "tools/call":
            continue
        params = message.get("params")
        if not isinstance(params, dict) or not isinstance(params.get("name"), str):
            continue
        try:
            check_call(params["name"], params.get("arguments"), token)
        except Denied as denied:
            denials.append((params["name"], denied))
    return denials


def _actor(token: AccessToken) -> str | None:
    act = (token.claims or {}).get("act")
    return act.get("sub") if isinstance(act, dict) else None
