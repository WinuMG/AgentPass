"""The calls this server makes to AgentPass, as its own client (CLIENT_ID / CLIENT_SECRET, HTTP Basic):

- introspect(token): "is this token still good right now?" (POST /introspect, RFC 7662). Used by pay: a CIBA
  payment token is single-use, so AgentPass answers "active" for it once only.
- report_denied(...): "I blocked this" (POST /audit/events), so the attempt shows in the console's Audit page.
- record_allowed(...): "I am about to do this" (POST /audit/events), written BEFORE the tool acts.

All fail safe. A failed introspection returns None, and pay then refuses. record_allowed answers False when
the row was not saved, and a tool that changes or reads a person's data then does nothing: no action without
a record of it. A failed report_denied is logged and dropped: it never changes the answer the caller already
got. At most MAX_REPORTS_IN_FLIGHT of those run at once, so a flood of refused calls cannot become a flood
of calls to AgentPass. Tokens are never logged.
"""

from __future__ import annotations

import base64
import logging
import threading
import uuid
from typing import Any
from urllib.parse import quote

import httpx
from mcp.server.auth.provider import AccessToken

from auth import person_and_actor
from settings import Settings

LOG = logging.getLogger("medibot.agentpass")

INTROSPECT_TIMEOUT = httpx.Timeout(5.0)
REPORT_TIMEOUT = httpx.Timeout(3.0)
MAX_REPORTS_IN_FLIGHT = 8


class AgentPassApi:
    def __init__(
        self,
        settings: Settings,
        *,
        transport: httpx.AsyncBaseTransport | None = None,
        max_reports_in_flight: int = MAX_REPORTS_IN_FLIGHT,
    ) -> None:
        self._settings = settings
        self._transport = transport
        self._max_reports = max_reports_in_flight
        self._reports = 0
        self._lock = threading.Lock()
        self._warned_no_secret = False

    async def introspect(self, token: str) -> dict[str, Any] | None:
        """AgentPass's answer as a JSON object, or None when there is no trustworthy answer."""
        if not self._has_secret():
            return None
        try:
            async with self._http(INTROSPECT_TIMEOUT) as http:
                response = await http.post(
                    self._settings.introspection_url,
                    data={"token": token, "token_type_hint": "access_token"},
                    headers=self._headers(),
                )
        except httpx.HTTPError as error:
            LOG.warning("Introspection failed: %s", type(error).__name__)
            return None
        if response.status_code != 200:
            LOG.warning("Introspection refused: HTTP %d", response.status_code)
            return None
        try:
            answer = response.json()
        except ValueError:
            LOG.warning("Introspection answer is not JSON")
            return None
        return answer if isinstance(answer, dict) else None

    async def report_denied(
        self, token: AccessToken, tool: str, reason: str, scope: str | None = None
    ) -> None:
        """Reports a refused call as mcp.access_denied. Never raises."""
        if not self._has_secret():
            return
        with self._lock:
            if self._reports >= self._max_reports:
                LOG.warning("Audit report dropped (too many in flight): tool=%r reason=%r", tool, reason)
                return
            self._reports += 1
        try:
            async with self._http(REPORT_TIMEOUT) as http:
                response = await http.post(
                    self._settings.audit_url,
                    json=denial_event(token, tool, reason, scope),
                    headers=self._headers(),
                )
            if response.status_code != 204:
                LOG.warning("Audit report refused: HTTP %d", response.status_code)
        except httpx.HTTPError as error:
            LOG.warning("Audit report failed: %s", type(error).__name__)
        finally:
            with self._lock:
                self._reports -= 1

    async def record_allowed(self, token: AccessToken, tool: str, scope: str | None = None) -> bool:
        """Records a call that passed every check as mcp.access_granted. True only when AgentPass saved it."""
        if not self._has_secret():
            return False
        try:
            async with self._http(REPORT_TIMEOUT) as http:
                response = await http.post(
                    self._settings.audit_url, json=granted_event(token, tool, scope), headers=self._headers()
                )
        except httpx.HTTPError as error:
            LOG.warning("Audit record failed: %s", type(error).__name__)
            return False
        if response.status_code != 204:
            LOG.warning("Audit record refused: HTTP %d", response.status_code)
            return False
        return True

    def _has_secret(self) -> bool:
        if self._settings.client_secret:
            return True
        if not self._warned_no_secret:
            self._warned_no_secret = True
            LOG.warning(
                "CLIENT_SECRET is not set: nothing can be recorded in AgentPass's audit log, so every tool "
                "that acts for a person is refused"
            )
        return False

    def _http(self, timeout: httpx.Timeout) -> httpx.AsyncClient:
        return httpx.AsyncClient(transport=self._transport, timeout=timeout, follow_redirects=False)

    def _headers(self) -> dict[str, str]:
        # RFC 6749, Section 2.3.1: id and secret are form-encoded before Base64 (AgentPass decodes them so).
        pair = quote(self._settings.client_id, safe="") + ":" + quote(self._settings.client_secret, safe="")
        return {
            "Authorization": "Basic " + base64.b64encode(pair.encode()).decode(),
            "Accept": "application/json",
        }


async def report_quietly(api: Any, token: AccessToken, tool: str, reason: str, scope: str | None) -> None:
    """api.report_denied, but a failure is only logged: a report must never change or break an answer."""
    try:
        await api.report_denied(token, tool, reason, scope)
    except Exception as error:
        LOG.warning("Audit report failed: %s", type(error).__name__)


def denial_event(token: AccessToken, tool: str, reason: str, scope: str | None) -> dict[str, str]:
    """The body of POST /audit/events: who was refused, through which agent, at which tool, and why."""
    return _event("mcp.access_denied", token, tool, scope, reason=reason)


def granted_event(token: AccessToken, tool: str, scope: str | None) -> dict[str, str]:
    """The body of POST /audit/events for a call that may go ahead: never its arguments or its result."""
    return _event("mcp.access_granted", token, tool, scope)


def _event(
    event_type: str, token: AccessToken, tool: str, scope: str | None, reason: str | None = None
) -> dict[str, str]:
    person, actor = person_and_actor(token)
    event = {
        "type": event_type,
        "user": person if _is_uuid(person) else None,
        "agent": actor,
        "client": token.client_id,
        "tool": tool,
        "reason": reason,
        "scope": scope,
    }
    return {name: value for name, value in event.items() if value is not None}


def _is_uuid(value: str | None) -> bool:
    if value is None:
        return False
    try:
        return str(uuid.UUID(value)) == value.lower()
    except ValueError:
        return False
