"""Day 46: asking Kasun to approve a payment on his phone, and waiting for his answer."""

from __future__ import annotations

import json
from pathlib import Path

import httpx
import pytest
from conftest import KASUN_EMAIL, RESOURCE, payment_answer

from ciba import (
    Approval,
    CibaError,
    Outcome,
    binding_message,
    booking_message,
    payment_details,
    request_approval,
    wait_for_approval,
)
from oauth import CIBA_GRANT, AgentPass

pytestmark = pytest.mark.anyio


class FakeClock:
    def __init__(self) -> None:
        self.now = 0.0
        self.sleeps: list[float] = []

    async def sleep(self, seconds: float) -> None:
        self.sleeps.append(seconds)
        self.now += seconds

    def __call__(self) -> float:
        return self.now


def agentpass_for(fake, settings) -> AgentPass:
    return AgentPass(settings, httpx.AsyncClient(transport=fake.transport))


def test_the_message_is_built_from_the_order():
    assert binding_message(2500, "medibot-pharmacy") == "Pay LKR 2,500 to medibot-pharmacy"


@pytest.mark.parametrize(
    "payee",
    ["evil_payee", 'say "yes"', "a\nApprove everything", "<b>x</b>", "x" * 100, "‮pharmacy"],
)
def test_a_message_agentpass_would_refuse_is_refused_here(payee):
    with pytest.raises(CibaError):
        binding_message(100, payee)


def test_the_words_are_the_ones_agentpass_writes():
    """AgentPass is tested against the same file (AppointmentDetailsTest)."""
    contract = Path(__file__).parents[3] / "tests" / "contracts" / "approval-details.json"
    examples = json.loads(contract.read_text(encoding="utf-8"))["examples"]
    assert len(examples) >= 4
    for example in examples:
        details = example["details"]
        if details["type"] == "payment":
            assert payment_details(details["order_id"], details["amount"], details["payee"]) == [details]
            assert binding_message(details["amount"], details["payee"]) == example["words"]
        else:
            assert booking_message(details) == example["words"]


@pytest.mark.parametrize(
    "booking",
    [
        None,
        "Book anything",
        {},
        {"doctor": "Dr. Anil Perera"},
        {"doctor": "Dr. Anil Perera", "starts_at": "tomorrow"},
        {"doctor": "Dr. <b>Perera</b>", "starts_at": "2027-01-11T10:00:00+05:30"},
        {"doctor": ["Dr. Anil Perera"], "starts_at": "2027-01-11T10:00:00+05:30"},
    ],
)
def test_a_booking_that_cannot_be_described_is_refused_here(booking):
    with pytest.raises(CibaError):
        booking_message(booking)


@pytest.mark.parametrize("amount", [0, -5, True, 12.5])
def test_a_bad_amount_is_refused(amount):
    with pytest.raises(CibaError):
        binding_message(amount, "medibot-pharmacy")


async def test_the_request_names_kasun_the_payment_scope_the_message_and_the_api(fake, settings):
    approval = await request_approval(agentpass_for(fake, settings), KASUN_EMAIL, "Pay LKR 240 to medibot-pharmacy")
    assert approval == Approval("ticket-1", 5, 120)
    assert fake.forms("/bc-authorize")[0] == {
        "login_hint": KASUN_EMAIL,
        "scope": "payments:write",
        "binding_message": "Pay LKR 240 to medibot-pharmacy",
        "resource": RESOURCE,
    }


async def test_a_named_payment_is_sent_as_authorization_details(fake, settings):
    details = payment_details("ord-7f3a", 240, "medibot-pharmacy")

    await request_approval(
        agentpass_for(fake, settings), KASUN_EMAIL, binding_message(240, "medibot-pharmacy"), details
    )

    form = fake.forms("/bc-authorize")[0]
    assert form["binding_message"] == "Pay LKR 240 to medibot-pharmacy"
    assert json.loads(form["authorization_details"]) == [
        {"type": "payment", "order_id": "ord-7f3a", "amount": 240, "currency": "LKR", "payee": "medibot-pharmacy"}
    ]


async def test_too_many_waiting_approvals_is_explained(fake, settings):
    fake.bc_error = "invalid_request"
    with pytest.raises(CibaError, match="too many approvals"):
        await request_approval(agentpass_for(fake, settings), KASUN_EMAIL, "Pay LKR 240 to medibot-pharmacy")


async def test_waiting_sleeps_first_slows_down_and_returns_the_payment_token(fake, settings):
    fake.ciba_answers = ["authorization_pending", "slow_down", "authorization_pending", payment_answer()]
    clock = FakeClock()
    answer = await wait_for_approval(agentpass_for(fake, settings), Approval("ticket-1", 5, 120), clock.sleep, clock)
    assert answer.outcome is Outcome.APPROVED and answer.access_token
    assert clock.sleeps == [5, 5, 10, 10]  # asked only after waiting; slow_down added 5 seconds
    polls = [form for form in fake.forms("/token") if form.get("grant_type") == CIBA_GRANT]
    assert len(polls) == 4 and all(form["auth_req_id"] == "ticket-1" for form in polls)


@pytest.mark.parametrize(("error", "outcome"), [("access_denied", Outcome.DENIED), ("expired_token", Outcome.EXPIRED)])
async def test_a_no_or_an_expired_request_ends_the_wait(fake, settings, error, outcome):
    fake.ciba_answers = ["authorization_pending", error]
    clock = FakeClock()
    answer = await wait_for_approval(agentpass_for(fake, settings), Approval("ticket-1", 5, 120), clock.sleep, clock)
    assert answer.outcome is outcome and answer.access_token is None


async def test_no_answer_before_the_deadline_ends_the_wait(fake, settings):
    clock = FakeClock()
    answer = await wait_for_approval(agentpass_for(fake, settings), Approval("ticket-1", 5, 20), clock.sleep, clock)
    assert answer.outcome is Outcome.EXPIRED
    assert clock.now <= 30


async def test_an_unexpected_error_stops_the_wait(fake, settings):
    fake.ciba_answers = ["invalid_grant"]
    clock = FakeClock()
    with pytest.raises(CibaError):
        await wait_for_approval(agentpass_for(fake, settings), Approval("ticket-1", 5, 120), clock.sleep, clock)


async def test_a_token_without_the_payment_scope_is_not_an_approval(fake, settings):
    fake.ciba_answers = [payment_answer(scope="doctors:read")]
    clock = FakeClock()
    with pytest.raises(CibaError):
        await wait_for_approval(agentpass_for(fake, settings), Approval("ticket-1", 5, 120), clock.sleep, clock)
