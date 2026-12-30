"""The calls this server makes to AgentPass, as its own client (CLIENT_ID / CLIENT_SECRET, HTTP Basic):

- authorize_tool(...): "may this tool act now?" (POST /internal/api/tool-authorizations), asked right before
  every tool acts. AgentPass checks the token, the agent, the consent and the approval as they are at this
  moment, uses a one-time approval up, and writes the audit row before it answers.
- report_denied(...): "I blocked this" (POST /audit/events), for a refusal this server decided itself, so the
  attempt shows in the console's Audit page.

Both fail safe. Anything but a clear decision about this very token is no decision (None), and the tool then
does nothing. There are no retries: a lost answer may have used an approval up. A failed report_denied is
logged and dropped: it never changes the answer the caller already got. At most MAX_REPORTS_IN_FLIGHT of those
run at once, so a flood of refused calls cannot become a flood of calls to AgentPass. Tokens are never logged.

One HTTP client is shared by all calls, so a tool call does not open a new connection each time.
"""

from __future__ import annotations

import base64
import logging
import threading
import uuid
from dataclasses import dataclass
from typing import Any
from urllib.parse import quote

import httpx
from mcp.server.auth.provider import AccessToken

from auth import person_and_actor
from settings import Settings

LOG = logging.getLogger("medibot.agentpass")

AUTHORIZE_TIMEOUT = httpx.Timeout(5.0)
REPORT_TIMEOUT = httpx.Timeout(3.0)
MAX_REPORTS_IN_FLIGHT = 8

ALLOWED = "allowed"
DENIED = "denied"
APPROVAL_REQUIRED = "approval_required"
MAX_RETRY_SECONDS = 3600


@dataclass(frozen=True)
class Decision:
    """AgentPass's decision about one tool call; `reason` is its short fixed word for it."""

    outcome: str
    reason: str


class TooManyCalls(Exception):
    """AgentPass did not decide, because this agent makes too many calls."""

    def __init__(self, retry_after: int | None) -> None:
        super().__init__("too many calls")
        self.retry_after = retry_after


class AgentPassApi:
    def __init__(
        self,
        settings: Settings,
        *,
        transport: httpx.AsyncBaseTransport | None = None,
        max_reports_in_flight: int = MAX_REPORTS_IN_FLIGHT,
    ) -> None:
        self._settings = settings
        self._http = httpx.AsyncClient(transport=transport, timeout=AUTHORIZE_TIMEOUT, follow_redirects=False)
        self._max_reports = max_reports_in_flight
        self._reports = 0
        self._lock = threading.Lock()
        self._warned_no_secret = False

    async def aclose(self) -> None:
        await self._http.aclose()

    async def authorize_tool(
        self, token: AccessToken, tool: str, operation: dict[str, Any] | None = None
    ) -> Decision | None:
        """AgentPass's decision about this call, or None when there is no trustworthy one: the tool must then
        do nothing. `operation` says exactly what the tool is about to do, for an action that needs the
        person's approval. Raises TooManyCalls when the agent is over its limit."""
        if not self._has_secret():
            return None
        question: dict[str, Any] = {"token": token.token, "action": tool}
        if operation is not None:
            question["operation"] = operation
        try:
            response = await self._http.post(
                self._settings.tool_authorization_url, json=question, headers=self._headers()
            )
        except httpx.HTTPError as error:
            LOG.warning("Tool authorization failed: %s", type(error).__name__)
            return None
        if response.status_code == 429:
            raise TooManyCalls(_seconds(response.headers.get("retry-after")))
        if response.status_code != 200:
            LOG.warning("Tool authorization refused: HTTP %d", response.status_code)
            return None
        try:
            answer = response.json()
        except ValueError:
            LOG.warning("Tool authorization answer is not JSON")
            return None
        return _decision(answer, token)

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
            response = await self._http.post(
                self._settings.audit_url,
                json=denial_event(token, tool, reason, scope),
                headers=self._headers(),
                timeout=REPORT_TIMEOUT,
            )
            if response.status_code != 204:
                LOG.warning("Audit report refused: HTTP %d", response.status_code)
        except httpx.HTTPError as error:
            LOG.warning("Audit report failed: %s", type(error).__name__)
        finally:
            with self._lock:
                self._reports -= 1

    def _has_secret(self) -> bool:
        if self._settings.client_secret:
            return True
        if not self._warned_no_secret:
            self._warned_no_secret = True
            LOG.warning(
                "CLIENT_SECRET is not set: AgentPass cannot be asked whether a tool may act, so every tool "
                "refuses every call"
            )
        return False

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
    """The body of POST /audit/events: who was refused, through which agent, at which tool, and why. Never the
    arguments."""
    person, actor = person_and_actor(token)
    event = {
        "type": "mcp.access_denied",
        "user": person if _is_uuid(person) else None,
        "agent": actor,
        "client": token.client_id,
        "tool": tool,
        "reason": reason,
        "scope": scope,
    }
    return {name: value for name, value in event.items() if value is not None}


def _decision(answer: Any, token: AccessToken) -> Decision | None:
    """The answer as a Decision; None unless it is one of the three and, for a yes, about this very token."""
    if not isinstance(answer, dict):
        LOG.warning("Tool authorization answer is not an object")
        return None
    outcome, reason = answer.get("decision"), answer.get("reasonCode")
    if outcome not in (ALLOWED, DENIED, APPROVAL_REQUIRED) or not isinstance(reason, str):
        LOG.warning("Tool authorization answer is not a decision")
        return None
    jti = (token.claims or {}).get("jti")
    if outcome != DENIED and (not jti or answer.get("jti") != jti):
        LOG.warning("Tool authorization answer is about another token")
        return None
    return Decision(outcome, reason)


def _seconds(value: str | None) -> int | None:
    if value is None or not value.isascii() or not value.isdigit() or len(value) > 6:
        return None
    return min(max(int(value), 1), MAX_RETRY_SECONDS)


def _is_uuid(value: str | None) -> bool:
    if value is None:
        return False
    try:
        return str(uuid.UUID(value)) == value.lower()
    except ValueError:
        return False
