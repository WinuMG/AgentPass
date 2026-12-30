"""The tool layer: the right small token on every call, retry once on 401, never on 403, and a payment the AI
cannot steer."""

from __future__ import annotations

import json
import time

import httpx
import jwt
import pytest
from conftest import KASUN_EMAIL, KASUN_SUB, access_token
from langchain_mcp_adapters.interceptors import MCPToolCallRequest
from mcp.shared.exceptions import McpError
from mcp.types import CallToolResult, ErrorData, TextContent
from mcp.types import Tool as McpTool

import tools as tools_module
from ciba import Answer, Outcome
from oauth import AgentPass, Login
from sessions import OrderRecord, Session
from tokens import LoginRequired, Tokens
from tools import MediBotTools, current_notify, current_session, current_turn, find_exception

pytestmark = pytest.mark.anyio


def logged_in_session() -> Session:
    session = Session(id="s1")
    session.login = Login(KASUN_SUB, KASUN_EMAIL, access_token(), time.time() + 900)
    return session


@pytest.fixture
def medibot(fake, settings) -> MediBotTools:
    agentpass = AgentPass(settings, httpx.AsyncClient(transport=fake.transport))
    return MediBotTools(agentpass, Tokens(agentpass), settings.mcp_url)


@pytest.fixture
def session() -> Session:
    session = logged_in_session()
    reset = current_session.set(session)
    yield session
    current_session.reset(reset)


@pytest.fixture
def notices() -> list[str]:
    seen: list[str] = []
    reset = current_notify.set(seen.append)
    yield seen
    current_notify.reset(reset)


def http_error(status: int) -> BaseException:
    """What the MCP client raises for an HTTP error: an exception group from its task group."""
    request = httpx.Request("POST", "http://localhost:8000/mcp")
    response = httpx.Response(status, request=request)
    return ExceptionGroup("task group", [httpx.HTTPStatusError("refused", request=request, response=response)])


def ok(structured: dict | None = None) -> CallToolResult:
    return CallToolResult(content=[TextContent(type="text", text="ok")], structuredContent=structured, isError=False)


class Handler:
    """Stands in for the MCP call; answers with the given results or raises the given errors, in order."""

    def __init__(self, *outcomes) -> None:
        self.outcomes = list(outcomes)
        self.requests: list[MCPToolCallRequest] = []

    async def __call__(self, request: MCPToolCallRequest):
        self.requests.append(request)
        outcome = self.outcomes.pop(0)
        if isinstance(outcome, BaseException):
            raise outcome
        return outcome

    def scopes(self) -> list[str]:
        tokens = [r.headers["Authorization"].removeprefix("Bearer ") for r in self.requests]
        return [jwt.decode(t, options={"verify_signature": False})["scope"] for t in tokens]


def call(name: str, **args) -> MCPToolCallRequest:
    return MCPToolCallRequest(name=name, args=args, server_name="medibot")


async def test_each_tool_gets_a_token_with_only_its_own_scope(medibot, session):
    handler = Handler(ok(), ok(), ok())
    for name in ("search_doctors", "book_appointment", "get_patient_record"):
        await medibot.authorize(call(name), handler)
    assert handler.scopes() == ["doctors:read", "appointments:book", "records:read"]
    assert session.login.access_token not in [r.headers["Authorization"] for r in handler.requests]


async def test_a_401_exchanges_again_and_retries_once(medibot, session, fake):
    handler = Handler(http_error(401), ok())
    result = await medibot.authorize(call("search_doctors"), handler)
    assert not result.isError
    assert len(handler.requests) == 2
    assert handler.requests[0].headers != handler.requests[1].headers  # a fresh token the second time
    assert fake.exchange_count == 2


def refused(error: str) -> CallToolResult:
    """The tool server's answer when AgentPass did not say yes."""
    text = [TextContent(type="text", text="This token is no longer valid; nothing was done")]
    return CallToolResult(content=text, structuredContent={"error": error, "message": "..."}, isError=True)


async def test_a_dead_token_is_replaced_and_the_tool_asked_once_more(medibot, session, fake):
    handler = Handler(refused("token_inactive"), ok())
    result = await medibot.authorize(call("book_appointment"), handler)
    assert not result.isError
    assert handler.requests[0].headers != handler.requests[1].headers
    assert fake.exchange_count == 2


async def test_a_second_dead_token_gives_up_and_says_why(medibot, session):
    handler = Handler(refused("token_inactive"), refused("token_inactive"))
    result = await medibot.authorize(call("book_appointment"), handler)
    assert result.isError and "no longer valid" in result.content[0].text
    assert len(handler.requests) == 2


async def test_after_a_suspension_the_person_has_to_log_in_again(medibot, session, fake):
    # The agent was suspended and activated: the small token is dead, and so is the login it came from.
    handler = Handler(ok(), refused("token_inactive"))
    await medibot.authorize(call("book_appointment"), handler)
    fake.exchange_errors = ["invalid_grant", "invalid_grant"]
    with pytest.raises(LoginRequired):
        await medibot.authorize(call("book_appointment"), handler)
    assert session.delegated == {}


async def test_any_other_refusal_is_told_to_the_ai_and_not_repeated(medibot, session, fake):
    handler = Handler(refused("insufficient_scope"))
    assert (await medibot.authorize(call("book_appointment"), handler)).isError
    assert len(handler.requests) == 1 and fake.exchange_count == 1


# A booking a person has to approve

BOOKING = {
    "type": "appointment",
    "doctor_id": "dr-perera",
    "doctor": "Dr. Anil Perera",
    "starts_at": "2027-01-11T10:00:00+05:30",
}
WORDS = "Book Dr. Anil Perera on 11 Jan 2027 at 10:00"


def needs_approval(operation: dict | None = BOOKING) -> CallToolResult:
    result = refused("approval_required")
    if operation is not None:
        result.structuredContent["operation"] = operation
    return result


async def test_a_booking_is_approved_on_the_phone_and_then_made(medibot, session, notices, approve, fake):
    approve.append(Answer(Outcome.APPROVED, "one-time-token"))
    handler = Handler(needs_approval(), ok({"id": "apt-1"}))
    # The AI writes the time in its own way; Kasun is asked with the clinic's words.
    result = await medibot.authorize(
        call("book_appointment", doctor_id="dr-perera", date_time="2027-01-11T10"), handler
    )
    assert not result.isError
    form = fake.forms("/bc-authorize")[0]
    assert form["scope"] == "appointments:book" and form["login_hint"] == KASUN_EMAIL
    assert form["binding_message"] == WORDS and json.loads(form["authorization_details"]) == [BOOKING]
    assert handler.requests[1].headers == {"Authorization": "Bearer one-time-token"}
    assert handler.requests[1].args == handler.requests[0].args
    assert notices == [f'Please approve the booking on your phone: "{WORDS}".', "Booked."]
    # The one-time token is never kept for another call.
    assert "one-time-token" not in str(session.delegated)


@pytest.mark.parametrize(
    ("outcome", "notice"),
    [(Outcome.DENIED, "Booking cancelled."), (Outcome.EXPIRED, "No answer, nothing was booked.")],
)
async def test_without_a_yes_nothing_is_booked(medibot, session, notices, approve, outcome, notice):
    approve.append(Answer(outcome))
    handler = Handler(needs_approval())
    result = await medibot.authorize(call("book_appointment"), handler)
    assert result.isError and "Nothing was booked" in result.content[0].text
    assert len(handler.requests) == 1 and notices[-1] == notice


async def test_a_booking_the_tool_server_did_not_describe_is_never_asked(medibot, session, notices, approve, fake):
    for operation in (None, {"type": "appointment"}):
        result = await medibot.authorize(call("book_appointment"), Handler(needs_approval(operation)))
        assert result.isError and "did not say what has to be approved" in result.content[0].text
    assert fake.forms("/bc-authorize") == []


async def test_a_refused_approval_request_books_nothing(medibot, session, notices, approve, fake):
    fake.bc_error = "unreachable_for_a_test"
    result = await medibot.authorize(call("book_appointment"), Handler(needs_approval()))
    assert result.isError and "Nothing was booked" in result.content[0].text
    assert notices[-1].startswith("Not booked")


async def test_a_slot_taken_while_the_person_decided_is_told(medibot, session, notices, approve):
    approve.append(Answer(Outcome.APPROVED, "one-time-token"))
    taken = CallToolResult(content=[TextContent(type="text", text="That slot is already taken")], isError=True)
    result = await medibot.authorize(call("book_appointment"), Handler(needs_approval(), taken))
    assert result.content[0].text == "That slot is already taken"
    assert "Booked." not in notices


async def test_a_booking_without_an_answer_after_the_approval_is_reported_as_unknown(medibot, session, approve):
    approve.append(Answer(Outcome.APPROVED, "one-time-token"))
    result = await medibot.authorize(call("book_appointment"), Handler(needs_approval(), network(httpx.ReadTimeout)))
    assert result.isError and "NOT known" in result.content[0].text


async def test_only_bookings_can_be_approved_this_way(medibot, session, approve, fake):
    result = await medibot.authorize(call("order_medicine"), Handler(needs_approval()))
    assert result.isError and fake.forms("/bc-authorize") == []


async def test_a_second_401_gives_up(medibot, session):
    handler = Handler(http_error(401), http_error(401))
    result = await medibot.authorize(call("search_doctors"), handler)
    assert result.isError and len(handler.requests) == 2


async def test_a_403_is_not_retried_and_is_told_to_the_ai(medibot, session, fake):
    handler = Handler(http_error(403))
    result = await medibot.authorize(call("get_patient_record", patient_id="someone-else"), handler)
    assert result.isError
    assert "Not allowed" in result.content[0].text
    assert len(handler.requests) == 1 and fake.exchange_count == 1


async def test_an_unreachable_tool_server_is_an_error_for_the_ai_not_a_crash(medibot, session):
    request = httpx.Request("POST", "http://localhost:8000/mcp")
    result = await medibot.authorize(
        call("search_doctors"), Handler(ExceptionGroup("tg", [httpx.ConnectError("down", request=request)]))
    )
    assert result.isError and "could not be reached" in result.content[0].text


async def test_an_mcp_protocol_error_is_an_error_for_the_ai(medibot, session):
    error = McpError(ErrorData(code=-32000, message="timeout"))
    result = await medibot.authorize(call("search_doctors"), Handler(error))
    assert result.isError


async def test_an_unexpected_bug_is_not_hidden(medibot, session):
    with pytest.raises(ZeroDivisionError):
        await medibot.authorize(call("search_doctors"), Handler(ZeroDivisionError()))


async def test_a_scope_kasun_did_not_allow_is_told_to_the_ai(medibot, session, fake):
    fake.exchange_errors = ["invalid_scope"]
    handler = Handler()
    result = await medibot.authorize(call("get_patient_record"), handler)
    assert result.isError and "not allowed" in result.content[0].text
    assert handler.requests == []


async def test_an_ended_consent_stops_the_chat(medibot, session, fake):
    fake.exchange_errors = ["invalid_grant", "invalid_grant"]
    with pytest.raises(LoginRequired):
        await medibot.authorize(call("search_doctors"), Handler())


async def test_the_ai_cannot_call_pay_directly(medibot, session):
    handler = Handler()
    result = await medibot.authorize(call("pay", order_id="o", amount=1, payee="me"), handler)
    assert result.isError and handler.requests == []


async def test_a_call_outside_a_chat_is_refused(medibot):
    handler = Handler()
    assert (await medibot.authorize(call("search_doctors"), handler)).isError
    assert handler.requests == []


def order_answer(**overrides) -> dict:
    order = {"id": "ord-1", "patient": KASUN_SUB, "total_lkr": 240, "payee": "medibot-pharmacy"}
    return {**order, **overrides}


def as_text(data: dict) -> CallToolResult:
    """How the real tool server answers with a dict: JSON text, no structuredContent."""
    return CallToolResult(content=[TextContent(type="text", text=json.dumps(data))], isError=False)


async def test_orders_are_remembered_from_the_tool_servers_answer(medibot, session):
    await medibot.authorize(call("order_medicine", items=[]), Handler(as_text(order_answer())))
    assert session.orders == {"ord-1": OrderRecord("ord-1", 240, "medibot-pharmacy")}


async def test_a_structured_answer_is_read_too(medibot, session):
    await medibot.authorize(call("order_medicine", items=[]), Handler(ok({"result": order_answer()})))
    assert "ord-1" in session.orders


@pytest.mark.parametrize(
    "answer",
    [
        order_answer(patient="someone-else"),
        order_answer(total_lkr="240"),
        order_answer(total_lkr=True),
        order_answer(total_lkr=0),
        order_answer(id=None),
    ],
)
async def test_an_order_that_is_not_kasuns_or_not_well_formed_is_not_remembered(medibot, session, answer):
    await medibot.authorize(call("order_medicine", items=[]), Handler(as_text(answer)))
    assert session.orders == {}


async def test_an_answer_that_is_not_json_is_ignored(medibot, session):
    not_json = CallToolResult(content=[TextContent(type="text", text="ordered!")], isError=False)
    await medibot.authorize(call("order_medicine", items=[]), Handler(not_json))
    assert session.orders == {}


async def test_a_refused_order_is_not_remembered(medibot, session):
    refused = CallToolResult(content=[TextContent(type="text", text="Unknown medicine")], isError=True)
    await medibot.authorize(call("order_medicine", items=[]), Handler(refused))
    assert session.orders == {}


def test_find_exception_looks_inside_groups_and_causes():
    inner = ValueError("x")
    try:
        raise RuntimeError("outer") from ExceptionGroup("g", [inner])
    except RuntimeError as error:
        assert find_exception(error, ValueError) is inner


def test_the_ai_gets_every_tool_but_pay_and_gets_pay_for_order(medibot):
    schema = {"type": "object", "properties": {}}
    listed = [McpTool(name=name, inputSchema=schema) for name in ("search_doctors", "pay", "unknown_tool")]
    names = [tool.name for tool in medibot.build(listed)]
    assert names == ["search_doctors", "pay_for_order"]


# Paying


@pytest.fixture
def approve(monkeypatch):
    """Kasun's answer on the phone, without waiting."""
    answers: list[Answer] = []

    async def answer(*_args, **_kwargs) -> Answer:
        return answers.pop(0)

    monkeypatch.setattr(tools_module, "wait_for_approval", answer)
    return answers


@pytest.fixture
def paid(monkeypatch, medibot):
    calls: list[tuple[str, str, dict]] = []
    results: list[CallToolResult] = []

    async def call_tool(token: str, name: str, arguments: dict) -> CallToolResult:
        calls.append((token, name, arguments))
        return results.pop(0) if results else as_text({"id": "pay-1"})

    monkeypatch.setattr(medibot, "call_tool", call_tool)
    return calls, results


async def test_paying_uses_the_orders_amount_and_payee_and_the_approved_token(
    medibot, session, notices, approve, paid, fake
):
    session.orders["ord-1"] = OrderRecord("ord-1", 2500, "medibot-pharmacy")
    approve.append(Answer(Outcome.APPROVED, "one-time-token"))
    text = await medibot.pay_for_order("ord-1")
    calls, _ = paid
    assert calls == [("one-time-token", "pay", {"order_id": "ord-1", "amount": 2500, "payee": "medibot-pharmacy"})]
    assert text == "Paid LKR 2,500 to medibot-pharmacy (payment pay-1)."
    assert fake.forms("/bc-authorize")[0]["binding_message"] == "Pay LKR 2,500 to medibot-pharmacy"
    assert fake.forms("/bc-authorize")[0]["login_hint"] == KASUN_EMAIL
    # The phone, the token and the tool server's pay all see exactly this order (RFC 9396).
    assert json.loads(fake.forms("/bc-authorize")[0]["authorization_details"]) == [
        {"type": "payment", "order_id": "ord-1", "amount": 2500, "currency": "LKR", "payee": "medibot-pharmacy"}
    ]
    assert notices == ['Please approve the payment on your phone: "Pay LKR 2,500 to medibot-pharmacy".', "Paid."]
    assert "ord-1" not in session.orders


async def test_an_order_not_placed_in_this_chat_is_not_paid(medibot, session, approve, paid, fake):
    text = await medibot.pay_for_order("ord-made-up-by-the-ai")
    assert text.startswith("Payment not made")
    assert fake.forms("/bc-authorize") == [] and paid[0] == []


async def test_a_no_on_the_phone_cancels_and_keeps_the_order(medibot, session, notices, approve, paid):
    session.orders["ord-1"] = OrderRecord("ord-1", 240, "medibot-pharmacy")
    approve.append(Answer(Outcome.DENIED))
    assert (await medibot.pay_for_order("ord-1")).startswith("Payment cancelled")
    assert notices[-1] == "Payment cancelled."
    assert paid[0] == [] and "ord-1" in session.orders


async def test_no_answer_means_no_payment(medibot, session, notices, approve, paid):
    session.orders["ord-1"] = OrderRecord("ord-1", 240, "medibot-pharmacy")
    approve.append(Answer(Outcome.EXPIRED))
    assert "not made" in await medibot.pay_for_order("ord-1")
    assert notices[-1] == "No answer, payment not made."
    assert paid[0] == [] and "ord-1" in session.orders


async def test_a_refused_payment_keeps_the_order(medibot, session, notices, approve, paid):
    session.orders["ord-1"] = OrderRecord("ord-1", 240, "medibot-pharmacy")
    approve.append(Answer(Outcome.APPROVED, "one-time-token"))
    paid[1].append(CallToolResult(content=[TextContent(type="text", text="already used")], isError=True))
    assert (await medibot.pay_for_order("ord-1")).startswith("Payment not made: already used")
    assert "ord-1" in session.orders


async def test_a_refused_approval_request_pays_nothing(medibot, session, notices, approve, paid, fake):
    session.orders["ord-1"] = OrderRecord("ord-1", 240, "medibot-pharmacy")
    fake.bc_error = "unknown_user_id"
    assert (await medibot.pay_for_order("ord-1")).startswith("Payment not made")
    assert paid[0] == [] and "ord-1" in session.orders


async def test_paying_after_the_login_ended_needs_a_new_login(medibot, session, approve, paid):
    session.login = Login(KASUN_SUB, KASUN_EMAIL, "old", time.time() - 1)
    with pytest.raises(LoginRequired):
        await medibot.pay_for_order("ord-1")


# No answer from the tool server: say what is known, never "nothing was done" when it may have been


def network(kind: type[httpx.HTTPError]) -> BaseException:
    return ExceptionGroup("task group", [kind("x", request=httpx.Request("POST", "http://localhost:8000/mcp"))])


@pytest.mark.parametrize("error", [httpx.ReadTimeout, httpx.RemoteProtocolError, httpx.ReadError])
async def test_an_order_without_an_answer_is_not_called_undone(medibot, session, error):
    result = await medibot.authorize(call("order_medicine", items=[]), Handler(network(error)))
    assert result.isError
    assert "NOT known" in result.content[0].text and "Nothing was done" not in result.content[0].text


async def test_a_server_error_or_protocol_timeout_is_also_unknown(medibot, session):
    timeout = McpError(ErrorData(code=-32001, message="timed out"))
    for error in (http_error(500), timeout):
        result = await medibot.authorize(call("book_appointment"), Handler(error))
        assert "NOT known" in result.content[0].text


@pytest.mark.parametrize("error", [httpx.ConnectError, httpx.ConnectTimeout])
async def test_no_connection_means_nothing_was_done(medibot, session, error):
    result = await medibot.authorize(call("order_medicine", items=[]), Handler(network(error)))
    assert "Nothing was done" in result.content[0].text


async def test_a_search_without_an_answer_can_simply_be_repeated(medibot, session):
    result = await medibot.authorize(call("search_doctors"), Handler(network(httpx.ReadTimeout)))
    assert "Try again later" in result.content[0].text and "NOT known" not in result.content[0].text


async def test_the_same_order_in_one_message_has_the_same_key(medibot, session):
    handler = Handler(ok(), ok(), ok(), ok())
    salbutamol, cetirizine = [{"name": "salbutamol inhaler", "quantity": 1}], [{"name": "cetirizine", "quantity": 1}]
    first_message = current_turn.set("a" * 32)
    await medibot.authorize(call("order_medicine", items=salbutamol), handler)
    await medibot.authorize(call("order_medicine", items=salbutamol), handler)
    await medibot.authorize(call("order_medicine", items=cetirizine), handler)
    current_turn.reset(first_message)
    second_message = current_turn.set("b" * 32)
    await medibot.authorize(call("order_medicine", items=salbutamol), handler)
    current_turn.reset(second_message)
    first, again, other, later = (request.headers["Idempotency-Key"] for request in handler.requests)
    assert first == again
    assert len({first, other, later}) == 3


async def test_an_order_repeated_after_a_401_keeps_its_key(medibot, session):
    handler = Handler(http_error(401), ok())
    await medibot.authorize(call("order_medicine", items=[]), handler)
    assert handler.requests[0].headers["Idempotency-Key"] == handler.requests[1].headers["Idempotency-Key"]


async def test_a_payment_without_an_answer_is_reported_as_unknown_and_can_be_tried_again(
    medibot, session, notices, approve, monkeypatch
):
    session.orders["ord-1"] = OrderRecord("ord-1", 1450, "medibot-pharmacy")
    approve.append(Answer(Outcome.APPROVED, "one-time-token"))

    async def no_answer(token, name, arguments):
        raise network(httpx.ReadTimeout)

    monkeypatch.setattr(medibot, "call_tool", no_answer)
    text = await medibot.pay_for_order("ord-1")
    assert "may or may not have gone through" in text
    assert "Payment not made" not in text and "Paid" not in " ".join(notices)
    assert "ord-1" in session.orders
