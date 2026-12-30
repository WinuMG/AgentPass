"""MediBot's tools: the MCP tool server's tools, each called with a small token for exactly its scope.

How a tool call works (an "interceptor" wraps every call the AI makes):
1. Look up the scope the tool needs (TOOL_SCOPES, the same map as medibot/mcp-server/scopes.py).
2. Get the delegated token for that scope (tokens.py) and send it as `Authorization: Bearer ...`.
3. HTTP 401 (the token expired) or the answer `token_inactive` (AgentPass no longer accepts it: the agent was
   suspended, or the person ended the permission): forget that token, exchange again, retry once. When the login
   itself is dead too, the exchange says so and the person has to log in again (tokens.LoginRequired).
   The answer `approval_required` (an administrator's rule: a person approves each booking): ask Kasun on his phone
   for exactly the booking the tool server says it would make, then call the tool again with that one-time token.
   HTTP 403 (not allowed): no retry; the AI is told it may not do this.
   Anything the tool server refuses comes back to the AI as an error message, so it can explain; it never crashes
   the chat. When the connection broke after the call was sent, the message says the result is unknown: it never
   claims that nothing was done.
4. An order the tool server created is remembered in the session (its id, total and payee, from the server's
   answer). Each order carries an Idempotency-Key made here (never by the AI): asking again for the same order while
   answering the same message gives the first order back instead of a second one.

Paying is different: the AI never sees the raw `pay` tool. It gets `pay_for_order(order_id)`, which takes the amount
and payee from the remembered order, asks Kasun on his phone (ciba.py), and only then calls `pay` with the one-time
token AgentPass gave after his approval. The AI cannot choose what is paid, how much, or to whom.

The session of the chat being answered is in `current_session`; messages for the page while the AI waits (such as
"approve on your phone") go through `current_notify`.
"""

from __future__ import annotations

import asyncio
import hashlib
import json
import logging
import uuid
from collections.abc import AsyncIterator, Callable, Iterator
from contextlib import asynccontextmanager
from contextvars import ContextVar
from typing import Any

import httpx
from langchain_core.tools import BaseTool, StructuredTool
from langchain_mcp_adapters.interceptors import MCPToolCallRequest
from langchain_mcp_adapters.tools import convert_mcp_tool_to_langchain_tool
from mcp import ClientSession
from mcp.client.streamable_http import streamable_http_client
from mcp.shared.exceptions import McpError
from mcp.types import CallToolResult, PaginatedRequestParams, TextContent
from mcp.types import Tool as McpTool
from pydantic import BaseModel, Field

from ciba import (
    BOOKING_SCOPE,
    CibaError,
    Outcome,
    binding_message,
    booking_message,
    payment_details,
    request_approval,
    wait_for_approval,
)
from oauth import AgentPass
from sessions import OrderRecord, Session
from tokens import LoginRequired, TokenError, Tokens

LOG = logging.getLogger("medibot.tools")

# Every MCP tool and the one scope its token must carry (medibot/mcp-server/scopes.py).
TOOL_SCOPES: dict[str, str] = {
    "search_doctors": "doctors:read",
    "book_appointment": "appointments:book",
    "order_medicine": "medicine:order",
    "pay": "payments:write",
    "get_patient_record": "records:read",
}
# Called only by pay_for_order, never by the AI directly.
HIDDEN_TOOLS = frozenset({"pay"})
# Tools that only read: when they get no answer, asking again is always safe.
READ_TOOLS = frozenset({"search_doctors", "get_patient_record"})
MCP_TIMEOUT_SECONDS = 30.0

current_session: ContextVar[Session | None] = ContextVar("current_session", default=None)
current_notify: ContextVar[Callable[[str], None] | None] = ContextVar("current_notify", default=None)
# A random id for the message being answered (web.py): part of every Idempotency-Key.
current_turn: ContextVar[str | None] = ContextVar("current_turn", default=None)


def notify(text: str) -> None:
    send = current_notify.get()
    if send is not None:
        send(text)


def error_result(text: str) -> CallToolResult:
    return CallToolResult(content=[TextContent(type="text", text=text)], isError=True)


def find_exception[E: BaseException](error: BaseException, kind: type[E]) -> E | None:
    """The first `kind` inside an exception, its groups (the MCP client raises from a task group) and causes."""
    return next((found for found in linked_exceptions(error) if isinstance(found, kind)), None)


def linked_exceptions(error: BaseException) -> Iterator[BaseException]:
    """An exception, everything in its groups, and what caused them; each once."""
    stack: list[BaseException] = [error]
    seen: set[int] = set()
    while stack:
        current = stack.pop()
        if id(current) in seen:
            continue
        seen.add(id(current))
        yield current
        if isinstance(current, BaseExceptionGroup):
            stack.extend(current.exceptions)
        for linked in (current.__cause__, current.__context__):
            if linked is not None:
                stack.append(linked)


def tool_data(result: CallToolResult) -> dict[str, Any]:
    """The JSON object a tool answered with. The tool server sends a plain dict as JSON text (no
    structuredContent), and a structured answer may be wrapped as {"result": ...}."""
    data: Any = result.structuredContent
    if isinstance(data, dict) and set(data) == {"result"}:
        data = data["result"]
    if data is None:
        text = "".join(part.text for part in result.content if isinstance(part, TextContent))
        try:
            data = json.loads(text)
        except ValueError:
            return {}
    return data if isinstance(data, dict) else {}


def refused_with(result: Any) -> str | None:
    """AgentPass's word for refusing this call ("token_inactive"), as the tool server passes it on."""
    if not isinstance(result, CallToolResult) or not result.isError:
        return None
    data = result.structuredContent
    error = data.get("error") if isinstance(data, dict) else None
    return error if isinstance(error, str) else None


def never_sent(error: BaseException) -> bool:
    """True when no connection to the tool server was ever made, so it cannot have done anything."""
    network = [found for found in linked_exceptions(error) if isinstance(found, httpx.HTTPError | McpError)]
    not_connected = httpx.ConnectError | httpx.ConnectTimeout | httpx.PoolTimeout
    return bool(network) and all(isinstance(found, not_connected) for found in network)


def outcome_unknown(error: BaseException) -> bool:
    """True when the call was sent but its answer never came (or was a server error): it may have been done."""
    status_error = find_exception(error, httpx.HTTPStatusError)
    if status_error is not None:
        return status_error.response.status_code >= 500
    broken = find_exception(error, httpx.HTTPError) or find_exception(error, McpError)
    return broken is not None and not never_sent(error)


def refusal(error: Exception, tool: str) -> str | None:
    """A message for the AI when the tool server or the network refused a call; None if it is something else."""
    if outcome_unknown(error):
        if tool in READ_TOOLS:
            return "The MediBot tools did not answer. Try again later."
        return (
            "The MediBot tools did not answer, so it is NOT known whether this was done. Tell the person so, and "
            "do not say that nothing happened."
        )
    status_error = find_exception(error, httpx.HTTPStatusError)
    if status_error is not None:
        status = status_error.response.status_code
        if status == 401:
            return "The MediBot tools did not accept MediBot's token. Nothing was done."
        if status == 403:
            return (
                "Not allowed: the MediBot tools refused this for the logged-in person (for example, another "
                "person's data, or a permission they have not given). Nothing was done; do not try again."
            )
        return f"The MediBot tools answered HTTP {status}. Nothing was done."
    if find_exception(error, httpx.HTTPError) is not None or find_exception(error, McpError) is not None:
        return "The MediBot tools could not be reached. Nothing was done; try again later."
    return None


def order_key(turn: str, arguments: dict[str, Any]) -> str:
    """The same order asked for again while answering one message gets the same key."""
    order = json.dumps(arguments, sort_keys=True, default=str)
    return hashlib.sha256(f"{turn}\n{order}".encode()).hexdigest()


class PayArgs(BaseModel):
    order_id: str = Field(max_length=100, description="The id of an order placed in this chat with order_medicine")


class MediBotTools:
    def __init__(self, agentpass: AgentPass, tokens: Tokens, mcp_url: str) -> None:
        self.agentpass = agentpass
        self.tokens = tokens
        self.mcp_url = mcp_url
        self.connection: dict[str, Any] = {
            "transport": "streamable_http",
            "url": mcp_url,
            "timeout": MCP_TIMEOUT_SECONDS,
        }
        self._tools: list[BaseTool] | None = None
        self._lock = asyncio.Lock()

    async def tools(self, session: Session) -> list[BaseTool]:
        """The tools for the AI. Listing them needs a valid token, so the first chat lists them with its own
        doctors:read token; the list is the same for everyone and is kept."""
        async with self._lock:
            if self._tools is None:
                token = await self.tokens.get_delegated_token(session, TOOL_SCOPES["search_doctors"])
                listed = await self.list_tools(token)
                self._tools = self.build(listed)
            return self._tools

    def build(self, listed: list[McpTool]) -> list[BaseTool]:
        tools: list[BaseTool] = []
        for tool in listed:
            if tool.name in HIDDEN_TOOLS:
                continue
            if tool.name not in TOOL_SCOPES:
                LOG.warning("tool %r has no known scope; not offered to the AI", tool.name)
                continue
            tools.append(
                convert_mcp_tool_to_langchain_tool(
                    None,
                    tool,
                    connection=self.connection,  # type: ignore[arg-type]
                    tool_interceptors=[self.authorize],
                    server_name="medibot",
                )
            )
        tools.append(
            StructuredTool.from_function(
                coroutine=self.pay_for_order,
                name="pay_for_order",
                description=(
                    "Pays one of the person's orders placed in this chat with order_medicine. Only give the order "
                    "id: the amount and payee come from the order. The person must approve it on their phone."
                ),
                args_schema=PayArgs,
            )
        )
        return tools

    # Every MCP call made by the AI

    async def authorize(self, request: MCPToolCallRequest, handler: Callable[..., Any]) -> Any:
        session = current_session.get()
        scope = TOOL_SCOPES.get(request.name)
        if session is None or scope is None or request.name in HIDDEN_TOOLS:
            return error_result("This tool cannot be used here.")
        turn = current_turn.get() or uuid.uuid4().hex
        for attempt in (1, 2):
            try:
                token = await self.tokens.get_delegated_token(session, scope)
            except TokenError as error:
                return error_result(str(error))
            headers = {"Authorization": f"Bearer {token}"}
            if request.name == "order_medicine":
                headers["Idempotency-Key"] = order_key(turn, request.args)
            try:
                result = await handler(request.override(headers=headers))
            except Exception as error:
                status_error = find_exception(error, httpx.HTTPStatusError)
                if status_error is not None and status_error.response.status_code == 401 and attempt == 1:
                    self.tokens.forget(session, scope)
                    continue
                message = refusal(error, request.name)
                if message is None:
                    raise
                LOG.info("tool=%s outcome=%s", request.name, "unknown" if outcome_unknown(error) else "refused")
                return error_result(message)
            if refused_with(result) == "token_inactive" and attempt == 1:
                # Nothing was done: the tool server asks AgentPass before it acts.
                self.tokens.forget(session, scope)
                continue
            if refused_with(result) == "approval_required" and request.name == "book_appointment":
                return await self._book_with_approval(session, request, handler, result)
            if request.name == "order_medicine":
                self._remember_order(session, result)
            return result
        return error_result("The MediBot tools did not accept MediBot's token. Nothing was done.")

    async def _book_with_approval(
        self, session: Session, request: MCPToolCallRequest, handler: Callable[..., Any], refused: CallToolResult
    ) -> Any:
        """Asks Kasun for exactly the booking the tool server described, never for the AI's words, and books it
        with the one-time token. If the slot or the rule changed meanwhile, the tool server says so."""
        if not session.logged_in() or session.login is None:
            raise LoginRequired()
        booking = (refused.structuredContent or {}).get("operation")
        try:
            message = booking_message(booking)
            approval = await request_approval(
                self.agentpass, session.login.email, message, [booking], scope=BOOKING_SCOPE
            )
            notify(f'Please approve the booking on your phone: "{message}".')
            answer = await wait_for_approval(self.agentpass, approval)
        except CibaError as error:
            notify(f"Not booked: {error}")
            return error_result(f"Nothing was booked: {error}")
        if answer.outcome is Outcome.DENIED:
            notify("Booking cancelled.")
            return error_result("Nothing was booked: the person did not approve it on their phone.")
        if answer.outcome is Outcome.EXPIRED or answer.access_token is None:
            notify("No answer, nothing was booked.")
            return error_result("Nothing was booked: no answer from the person's phone in time.")
        try:
            result = await handler(request.override(headers={"Authorization": f"Bearer {answer.access_token}"}))
        except Exception as error:
            text = refusal(error, request.name)
            if text is None:
                raise
            return error_result(text)
        if isinstance(result, CallToolResult) and not result.isError:
            notify("Booked.")
        return result

    @staticmethod
    def _remember_order(session: Session, result: Any) -> None:
        if not isinstance(result, CallToolResult) or result.isError or session.login is None:
            return
        order = tool_data(result)
        order_id, total, payee = order.get("id"), order.get("total_lkr"), order.get("payee")
        valid_total = isinstance(total, int) and not isinstance(total, bool) and total > 0
        own = order.get("patient") == session.login.sub
        if own and isinstance(order_id, str) and valid_total and isinstance(payee, str):
            session.orders[order_id] = OrderRecord(order_id, total, payee)

    # Paying

    async def pay_for_order(self, order_id: str) -> str:
        session = current_session.get()
        if session is None:
            return "Payment not made: no chat session."
        if not session.logged_in() or session.login is None:
            raise LoginRequired()
        # Taken out while it is being paid, so two payments of one order cannot run at once.
        order = session.orders.pop(order_id, None)
        if order is None:
            return "Payment not made: there is no unpaid order with this id in this chat. Order the medicine first."
        paid = False
        try:
            try:
                message = binding_message(order.total_lkr, order.payee)
                approval = await request_approval(
                    self.agentpass,
                    session.login.email,
                    message,
                    payment_details(order.order_id, order.total_lkr, order.payee),
                )
                notify(f'Please approve the payment on your phone: "{message}".')
                answer = await wait_for_approval(self.agentpass, approval)
            except CibaError as error:
                notify(f"Payment not made: {error}")
                return f"Payment not made: {error}"
            if answer.outcome is Outcome.DENIED:
                notify("Payment cancelled.")
                return "Payment cancelled: the person did not approve it on their phone."
            if answer.outcome is Outcome.EXPIRED or answer.access_token is None:
                notify("No answer, payment not made.")
                return "No answer from the person's phone in time, so the payment was not made."
            paid, text = await self._pay(answer.access_token, order)
            notify("Paid." if paid else text)
            return text
        finally:
            if not paid:
                session.orders[order_id] = order

    async def _pay(self, token: str, order: OrderRecord) -> tuple[bool, str]:
        """Whether the tool server confirmed the payment, and what to tell the person."""
        arguments = {"order_id": order.order_id, "amount": order.total_lkr, "payee": order.payee}
        try:
            result = await self.call_tool(token, "pay", arguments)
        except Exception as error:
            message = refusal(error, "pay")
            if message is None:
                raise
            if outcome_unknown(error):
                # The order stays in the chat: the tool server pays an order once, so trying again cannot pay twice.
                return False, (
                    "The payment could not be confirmed: the MediBot tools did not answer, so it may or may not have "
                    "gone through. Trying again is safe: an order can only be paid once."
                )
            return False, f"Payment not made: {message}"
        if result.isError:
            text = " ".join(part.text for part in result.content if isinstance(part, TextContent))
            return False, f"Payment not made: {text or 'the tool server refused it'}"
        payment = tool_data(result)
        return True, f"Paid LKR {order.total_lkr:,} to {order.payee} (payment {payment.get('id', 'recorded')})."

    # Plain MCP calls with one token

    @asynccontextmanager
    async def _session_with(self, token: str) -> AsyncIterator[ClientSession]:
        headers = {"Authorization": f"Bearer {token}"}
        async with httpx.AsyncClient(headers=headers, timeout=MCP_TIMEOUT_SECONDS) as http:
            async with streamable_http_client(self.mcp_url, http_client=http) as (read, write, _):
                async with ClientSession(read, write) as mcp_session:
                    await mcp_session.initialize()
                    yield mcp_session

    async def list_tools(self, token: str) -> list[McpTool]:
        async with self._session_with(token) as mcp_session:
            listed: list[McpTool] = []
            cursor: str | None = None
            for _ in range(100):
                page = await mcp_session.list_tools(params=PaginatedRequestParams(cursor=cursor) if cursor else None)
                listed.extend(page.tools)
                if not page.nextCursor:
                    return listed
                cursor = page.nextCursor
            raise RuntimeError("the tool list never ended")

    async def call_tool(self, token: str, name: str, arguments: dict[str, Any]) -> CallToolResult:
        async with self._session_with(token) as mcp_session:
            return await mcp_session.call_tool(name, arguments)
