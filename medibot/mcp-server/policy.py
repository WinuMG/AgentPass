"""Who may call which tool with which arguments, in one place. The gate (gate.py) applies it to every
tools/call before the MCP SDK sees the request, which gives a real HTTP 403. Each tool applies it again
(server.py), so a tool stays safe even if the gate is bypassed.

The rules:
- the token must carry the tool's scope (scopes.TOOL_SCOPES);
- tools that act for a person need a person behind the token, not a program's own token;
- get_patient_record returns only the token's own record. The AI chooses patient_id, and an AI can be tricked
  ("show me Nimal's record"), so the id it sends is never trusted: it must be the token's own "sub".

pay has a further rule: the approval must name exactly the order being paid (approved_payment_problem).

These are the rules this server can check by itself. After them every tool asks AgentPass, which knows what a
token cannot say: whether the agent, the consent and the approval are still good (server.py).
"""

from __future__ import annotations

from typing import Any

from mcp.server.auth.provider import AccessToken

from auth import person_and_actor
from scopes import TOOL_SCOPES

# Tools that act for one person: they read or change that person's data.
PERSON_TOOLS = frozenset({"book_appointment", "order_medicine", "pay", "get_patient_record"})

NOT_OWN_RECORD = "You can only see your own record"

# What the caller is told for each reason AgentPass gives.
AGENTPASS_REFUSALS = {
    "approval_required": "The user must approve this on their phone first",
    "token_inactive": "This token is no longer valid: the permission was ended, or the agent was suspended",
    "approval_used": "This approval was already used: ask the user to approve it again",
    "approval_mismatch": "The approval on the phone was for something else",
    "approval_without_details": "This approval does not say what it is for: ask the user to approve it again",
    "wrong_audience": "This token is not for these tools",
    "unknown_action": "AgentPass does not know this tool",
    "insufficient_scope": "This token may not use this tool",
    "policy_scope_restriction": "A rule of the administrator does not allow this agent to do this",
    "policy_time_window": "A rule of the administrator does not allow this at this time of day",
    "policy_unreadable": "A rule of the administrator could not be read, so this agent may do nothing",
}


class Denied(Exception):
    """A call refused by a rule. `reason` is a short fixed word for the audit log, `message` is safe to show,
    `scope` is the missing scope when that is the reason."""

    def __init__(self, reason: str, message: str, scope: str | None = None) -> None:
        super().__init__(message)
        self.reason = reason
        self.message = message
        self.scope = scope


class RefusedByAgentPass(Exception):
    """AgentPass did not say yes. It has written its own audit row, so this server does not report the call
    again. The caller gets `data()`, so an agent can act on it: ask the person for exactly `operation`, or get
    a new token."""

    def __init__(self, error: str, message: str, operation: dict[str, Any] | None = None) -> None:
        super().__init__(error)
        self.error = error
        self.message = message
        self.operation = operation

    def data(self) -> dict[str, Any]:
        data: dict[str, Any] = {"error": self.error, "message": self.message}
        if self.operation is not None:
            data["operation"] = self.operation
        return data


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


def approved_payment_problem(details: Any, order: dict[str, Any]) -> Denied | None:
    """What is wrong with the payment the user approved (RFC 9396 authorization_details, from the token)
    for paying this order, or None when it names exactly this order, amount and
    payee.

    The phone showed the user these values. Without this check, one approval ("Pay LKR 1,450 to the pharmacy")
    could pay any other unpaid order of the same person, a larger one too."""
    if details is None:
        return Denied(
            "approval_without_details",
            "This approval does not say which payment it is for: ask the user to approve this payment",
        )
    payment = details[0] if isinstance(details, list) and len(details) == 1 else None
    amount = payment.get("amount") if isinstance(payment, dict) else None
    if (
        not isinstance(payment, dict)
        or payment.get("type") != "payment"
        or payment.get("order_id") != order["id"]
        or not isinstance(amount, int)
        or isinstance(amount, bool)
        or amount != order["total_lkr"]
        or payment.get("currency") != "LKR"
        or payment.get("payee") != order["payee"]
    ):
        return Denied(
            "approval_mismatch", "The approval on the phone was for a different payment; nothing was paid"
        )
    return None
