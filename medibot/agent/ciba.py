"""Kasun's approval on his phone (Day 46): CIBA (OpenID Client-Initiated Backchannel Authentication).

Paying always needs it: Token Exchange can never give `payments:write` (it is a risky scope). A booking needs it when
an administrator made a rule for that; the tool server then answers `approval_required`. MediBot asks AgentPass to ask
Kasun:

1. binding_message() and booking_message(): the words Kasun approves, built from the tool server's own data (its
   order, or the booking it would make), never from the AI's words, so the AI cannot make him approve something
   else. They must pass AgentPass's plain-text rule (letters, digits, spaces, simple punctuation, at most 100
   characters); words that would not are refused here. AgentPass writes the same words itself and compares
   (tests/contracts/approval-details.json).
2. request_approval(): POST /bc-authorize with login_hint (his email, from his checked ID token), the scope and the
   message. AgentPass answers with a ticket (auth_req_id), how often to ask (interval) and for how long.
3. wait_for_approval(): asks /token every `interval` seconds. It sleeps first (asking within the interval gets
   slow_down), adds 5 seconds on slow_down, and stops on a token, access_denied, expired_token or the deadline.

The token that comes back is good for that one action only (`single_use`) and 5 minutes; it is never cached.
"""

from __future__ import annotations

import asyncio
import enum
import json
import re
import time
from collections.abc import Awaitable, Callable
from dataclasses import dataclass
from datetime import datetime
from typing import Any

from oauth import CIBA_GRANT, AgentPass, AgentPassError

PAYMENT_SCOPE = "payments:write"
BOOKING_SCOPE = "appointments:book"
MAX_BINDING_MESSAGE = 100
# AgentPass's rule (web/PlainText.java), kept to plain ASCII here because we only ever build it from our own data.
_PLAIN = re.compile(r"[A-Za-z0-9 .,:;!?'()\-/&%+#@]+")
SLOW_DOWN_SECONDS = 5
MAX_INTERVAL_SECONDS = 60
# Not strftime("%b"), which speaks the language of the computer.
_MONTHS = ("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")


class CibaError(Exception):
    """The approval could not be asked for or waited on; the message is safe to show."""


class Outcome(enum.Enum):
    APPROVED = "approved"
    DENIED = "denied"
    EXPIRED = "expired"


@dataclass(frozen=True)
class Approval:
    auth_req_id: str
    interval: int
    expires_in: int
    scope: str = PAYMENT_SCOPE


@dataclass(frozen=True)
class Answer:
    outcome: Outcome
    access_token: str | None = None


def binding_message(amount_lkr: int, payee: str) -> str:
    """ "Pay LKR 2,500 to medibot-pharmacy". Raises CibaError when AgentPass would refuse it."""
    if not isinstance(amount_lkr, int) or isinstance(amount_lkr, bool) or amount_lkr <= 0:
        raise CibaError("The order has no valid amount")
    return _plain(f"Pay LKR {amount_lkr:,} to {payee}", "payment")


def booking_message(booking: Any) -> str:
    """ "Book Dr. Anil Perera on 11 Jan 2027 at 10:00", from the booking the tool server says it would make (its
    `operation`). Raises CibaError for anything else."""
    doctor = booking.get("doctor") if isinstance(booking, dict) else None
    starts_at = booking.get("starts_at") if isinstance(booking, dict) else None
    if booking is None or not isinstance(doctor, str) or not isinstance(starts_at, str):
        raise CibaError("The tool server did not say what has to be approved")
    try:
        starts = datetime.fromisoformat(starts_at)
    except ValueError as error:
        raise CibaError("The booking has no valid time") from error
    day = f"{starts.day} {_MONTHS[starts.month - 1]} {starts.year}"
    return _plain(f"Book {doctor} on {day} at {starts:%H:%M}", "booking")


def _plain(message: str, what: str) -> str:
    if len(message) > MAX_BINDING_MESSAGE or not _PLAIN.fullmatch(message):
        raise CibaError(f"This {what} cannot be described safely for approval")
    return message


def payment_details(order_id: str, amount_lkr: int, payee: str) -> list[dict]:
    """The one payment the person approves (RFC 9396 authorization_details), from the tool server's own order.
    AgentPass shows these values on the phone and signs them into the payment token, and the tool server's pay
    refuses any other order, amount or payee. Must say the same as binding_message()."""
    return [{"type": "payment", "order_id": order_id, "amount": amount_lkr, "currency": "LKR", "payee": payee}]


async def request_approval(
    agentpass: AgentPass,
    login_hint: str,
    message: str,
    authorization_details: list[dict] | None = None,
    scope: str = PAYMENT_SCOPE,
) -> Approval:
    provider = await agentpass.metadata()
    endpoint = provider.backchannel_authentication_endpoint
    if not endpoint or CIBA_GRANT not in provider.grant_types_supported:
        raise CibaError("AgentPass does not offer phone approvals (CIBA)")
    form = {
        "login_hint": login_hint,
        "scope": scope,
        "binding_message": message,
        "resource": agentpass.settings.resource,
    }
    if authorization_details is not None:
        form["authorization_details"] = json.dumps(authorization_details, separators=(",", ":"))
    try:
        body = await agentpass.post_form(endpoint, form)
    except AgentPassError as error:
        raise CibaError(_request_problem(error)) from error
    ticket, interval, expires_in = body.get("auth_req_id"), body.get("interval", 5), body.get("expires_in")
    if not isinstance(ticket, str) or not isinstance(interval, int) or not isinstance(expires_in, int):
        raise CibaError("AgentPass answered the approval request in an unexpected way")
    return Approval(ticket, max(1, interval), expires_in, scope)


async def wait_for_approval(
    agentpass: AgentPass,
    approval: Approval,
    sleep: Callable[[float], Awaitable[object]] = asyncio.sleep,
    clock: Callable[[], float] = time.monotonic,
) -> Answer:
    provider = await agentpass.metadata()
    interval = approval.interval
    deadline = clock() + approval.expires_in
    while True:
        await sleep(interval)
        if clock() > deadline + interval:
            return Answer(Outcome.EXPIRED)
        try:
            body = await agentpass.post_form(
                provider.token_endpoint, {"grant_type": CIBA_GRANT, "auth_req_id": approval.auth_req_id}
            )
        except AgentPassError as error:
            if error.error == "authorization_pending":
                continue
            if error.error == "slow_down":
                interval = min(interval + SLOW_DOWN_SECONDS, MAX_INTERVAL_SECONDS)
                continue
            if error.error == "unreachable":
                continue  # a network blip: keep asking until the deadline
            if error.error == "access_denied":
                return Answer(Outcome.DENIED)
            if error.error == "expired_token":
                return Answer(Outcome.EXPIRED)
            raise CibaError(f"Waiting for the approval failed ({error.error})") from error
        token = body.get("access_token")
        if not isinstance(token, str) or approval.scope not in str(body.get("scope", "")).split():
            raise CibaError("AgentPass's approval did not carry the token for it")
        return Answer(Outcome.APPROVED, token)


def _request_problem(error: AgentPassError) -> str:
    if error.error == "unknown_user_id":
        return "AgentPass cannot ask this person (no account, or MediBot is not allowed for them any more)"
    if error.error == "invalid_binding_message":
        return "AgentPass refused the description"
    if error.error == "invalid_authorization_details":
        return "AgentPass refused the details of what has to be approved"
    if error.error == "invalid_request" and "waiting" in error.description.lower():
        return "There are already too many approvals waiting on the phone; answer or let them expire first"
    if error.error == "unreachable":
        return "AgentPass could not be reached"
    return f"AgentPass refused the approval request ({error.error})"
