"""Who may call which tool with which arguments, in one place. The gate (gate.py) applies it to every
tools/call before the MCP SDK sees the request, which gives a real HTTP 403. Each tool applies it again
(server.py), so a tool stays safe even if the gate is bypassed.

The rules:
- the token must carry the tool's scope (scopes.TOOL_SCOPES);
- tools that act for a person need a person behind the token, not a program's own token;
- get_patient_record returns only the token's own record. The AI chooses patient_id, and an AI can be tricked
  ("show me Nimal's record"), so the id it sends is never trusted: it must be the token's own "sub".

pay has further rules that need AgentPass's answer (approval_problem below).
"""

from __future__ import annotations

from typing import Any

from mcp.server.auth.provider import AccessToken

from auth import person_and_actor
from scopes import TOOL_SCOPES

# Tools that act for one person: they read or change that person's data.
PERSON_TOOLS = frozenset({"book_appointment", "order_medicine", "pay", "get_patient_record"})

NOT_OWN_RECORD = "You can only see your own record"


class Denied(Exception):
    """A call refused by a rule. `reason` is a short fixed word for the audit log, `message` is safe to show,
    `scope` is the missing scope when that is the reason."""

    def __init__(self, reason: str, message: str, scope: str | None = None) -> None:
        super().__init__(message)
        self.reason = reason
        self.message = message
        self.scope = scope


def check_call(tool: str, arguments: Any, token: AccessToken) -> None:
    """Raises Denied when this token may not make this call. A tool this server does not have passes: the SDK
    answers that it does not exist."""
    required = TOOL_SCOPES.get(tool)
    if required is None:
        return
    if required not in token.scopes:
        raise Denied("insufficient_scope", f"This token may not use {tool}; it needs {required}", required)
    if tool not in PERSON_TOOLS:
        return
    person, _ = person_and_actor(token)
    if person is None:
        raise Denied("no_person", "A person must be behind this token: use a token that acts for the patient")
    if tool == "get_patient_record":
        patient_id = arguments.get("patient_id") if isinstance(arguments, dict) else None
        # Anything that is not text is left to the SDK's argument check; the tool checks again after it.
        if isinstance(patient_id, str) and patient_id != person:
            raise Denied("not_own_record", NOT_OWN_RECORD)


def approval_problem(answer: dict[str, Any], token: AccessToken, resource: str, issuer: str) -> Denied | None:
    """What is wrong with AgentPass's introspection answer for a payment token, or None when it is a live,
    one-time approval for exactly this token. Everything is compared, not just "active": an answer about
    another token, or for another API, must never approve a payment."""
    if answer.get("active") is not True:
        return Denied(
            "token_inactive",
            "This payment approval is no longer valid (already used, cancelled or expired): "
            "ask the user to approve the payment again",
        )
    if answer.get("single_use") is not True:
        return Denied("not_single_use", "A payment needs the user's one-time approval on their phone (CIBA)")
    claims = token.claims or {}
    _, actor = person_and_actor(token)
    act = answer.get("act")
    audience = answer.get("aud")
    audiences = audience if isinstance(audience, list) else [audience]
    scopes = answer.get("scope")
    if (
        answer.get("iss") != issuer
        or answer.get("sub") != token.subject
        or answer.get("client_id") != token.client_id
        or answer.get("jti") != claims.get("jti")
        or resource not in audiences
        or not isinstance(scopes, str)
        or TOOL_SCOPES["pay"] not in scopes.split()
        or (act.get("sub") if isinstance(act, dict) else None) != actor
    ):
        return Denied(
            "introspection_mismatch", "AgentPass's answer does not match this token: payment refused"
        )
    return None
