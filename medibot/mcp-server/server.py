"""MediBot MCP server: the "tool shop". It accepts AgentPass tokens but never makes any.

    uv run python server.py        # http://localhost:8000/mcp (Streamable HTTP)

Every request to /mcp is checked before any tool runs (auth.py, gate.py): signed by AgentPass, for this server
("aud"), not expired, and allowed to make each call it contains (policy.py: the tool's scope, a person behind
the token, only their own record). Each tool checks the policy again, and uses the token's "sub" (the person)
and "act.sub" (the AI agent acting for them). Clients without a token get a 401 that points to
GET /.well-known/oauth-protected-resource, which says where to get one (RFC 9728).

Every tool call is logged (tool, sub, act, outcome; never the token or the arguments). AgentPass's audit log
gets every refusal, and every allowed call before the tool acts: a tool that acts for a person does nothing
when that row cannot be saved.
"""

from __future__ import annotations

import logging
import time
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from datetime import UTC, datetime
from typing import Annotated, Any

from mcp.server.auth.middleware.auth_context import AuthContextMiddleware, get_access_token
from mcp.server.auth.middleware.bearer_auth import BearerAuthBackend
from mcp.server.auth.provider import AccessToken
from mcp.server.mcpserver import MCPServer
from mcp.server.mcpserver.exceptions import ToolError
from mcp.server.transport_security import TransportSecuritySettings
from pydantic import AnyHttpUrl, BaseModel, ConfigDict, Field
from starlette.middleware.authentication import AuthenticationMiddleware
from starlette.requests import Request
from starlette.responses import JSONResponse

from agentpass_api import AgentPassApi, report_quietly
from auth import AgentPassTokenVerifier, person_and_actor
from data import CLINIC_TIME, MAX_ORDER_LINES, MAX_QUANTITY, BookingError, OrderError, Store
from gate import McpGate, idempotency_key
from policy import Denied, approval_problem, approved_payment_problem, check_call
from scopes import TOOL_SCOPES, protected_resource_metadata
from settings import Settings, authorization_server_problem

CALLS = logging.getLogger("medibot.calls")

MAX_TEXT = 100


class OrderLine(BaseModel):
    """One medicine in an order. Prices are not part of it: the server knows them."""

    model_config = ConfigDict(extra="forbid")

    name: Annotated[str, Field(min_length=1, max_length=MAX_TEXT)]
    quantity: Annotated[int, Field(strict=True, ge=1, le=MAX_QUANTITY)]


def build_server(settings: Settings, store: Store, api: Any, now: Any = None) -> MCPServer:
    """The MCP server with its tools. `api` talks to AgentPass (agentpass_api.AgentPassApi or a test double);
    `now` lets tests fix the clock."""
    clock = now or (lambda: datetime.now(UTC))
    mcp = MCPServer(
        "MediBot",
        instructions=(
            "Find doctors, book appointments, order medicine, pay for orders and read the medical record of "
            "the person whose AgentPass token you hold. Paying needs that person's approval on their phone."
        ),
    )

    @asynccontextmanager
    async def guarded(tool: str, arguments: dict[str, Any]) -> AsyncIterator[AccessToken]:
        """Runs one tool call: checks the policy, yields the token, reports a refusal to AgentPass, and logs
        the call. A Denied raised by the tool itself (pay's own rules) is handled the same way."""
        token = get_access_token()
        if token is None:
            raise ToolError("Not authenticated")
        started = time.perf_counter()
        outcome = "ok"
        try:
            check_call(tool, arguments, token)
            if tool in settings.introspect_tools:
                await still_valid(token)
            yield token
        except Denied as denied:
            outcome = "denied reason=" + denied.reason
            await report_quietly(api, token, tool, denied.reason, denied.scope)
            raise ToolError(denied.message) from None
        except ToolError:
            outcome = "refused"
            raise
        except BaseException:
            outcome = "error"
            raise
        finally:
            _, actor = person_and_actor(token)
            CALLS.info(
                "tool=%r sub=%r act=%r outcome=%s ms=%d",
                tool,
                token.subject,
                actor,
                outcome,
                (time.perf_counter() - started) * 1000,
            )

    async def recorded(tool: str, token: AccessToken, nothing: str) -> None:
        """Call after every check, right before acting. Nothing happens for a person without an audit row."""
        if not await api.record_allowed(token, tool, TOOL_SCOPES[tool]):
            raise ToolError(f"This could not be recorded in AgentPass's audit log, so {nothing}")

    async def still_valid(token: AccessToken) -> None:
        """For INTROSPECT_TOOLS: asks AgentPass whether this very token is still good, so a revoked consent or
        a disabled account stops the tool at once instead of when the token expires."""
        answer = await api.introspect(token.token)
        if answer is None:
            raise ToolError("Could not confirm this token with AgentPass; nothing was done")
        if (
            answer.get("active") is not True
            or answer.get("sub") != token.subject
            or answer.get("jti") != (token.claims or {}).get("jti")
        ):
            raise Denied(
                "token_inactive", "This token is no longer valid: the permission was revoked or ended"
            )

    @mcp.custom_route("/.well-known/oauth-protected-resource", methods=["GET"])
    async def metadata(_: Request) -> JSONResponse:
        return JSONResponse(
            protected_resource_metadata(settings),
            headers={
                "Access-Control-Allow-Origin": "*",
                "Cache-Control": "public, max-age=300",
            },
        )

    @mcp.tool()
    async def search_doctors(specialty: str | None = None, date: str | None = None) -> list[dict]:
        """Doctors, optionally of one specialty ("cardiology"); with a date (YYYY-MM-DD), their free times."""
        async with guarded("search_doctors", {"specialty": specialty, "date": date}) as token:
            if specialty is not None and len(specialty) > MAX_TEXT:
                raise ToolError("specialty is too long")
            day = None
            if date is not None:
                try:
                    day = datetime.strptime(date, "%Y-%m-%d").replace(tzinfo=CLINIC_TIME)
                except ValueError as error:
                    raise ToolError("date must look like 2026-12-20") from error
            # Public information, nobody's data: a search still works when the audit log cannot be reached.
            await api.record_allowed(token, "search_doctors", TOOL_SCOPES["search_doctors"])
            wanted = specialty.strip().lower() if specialty else None
            found = []
            for doctor in store.doctors:
                if wanted and doctor["specialty"] != wanted:
                    continue
                entry = {key: doctor[key] for key in ("id", "name", "specialty", "hospital", "fee_lkr")}
                entry["weekly_slots"] = doctor["slots"]
                if day is not None:
                    entry["free_slots"] = store.free_slots(doctor, day)
                found.append(entry)
            return found

    @mcp.tool()
    async def book_appointment(doctor_id: str, date_time: str) -> dict:
        """Books one of a doctor's free slots for the person this token belongs to. date_time is ISO 8601,
        e.g. 2026-12-21T09:00 (Sri Lanka time unless an offset is given)."""
        async with guarded("book_appointment", {"doctor_id": doctor_id, "date_time": date_time}) as token:
            patient, actor = person_and_actor(token)
            if len(doctor_id) > MAX_TEXT or len(date_time) > MAX_TEXT:
                raise ToolError("doctor_id or date_time is too long")
            try:
                starts = datetime.fromisoformat(date_time)
            except ValueError as error:
                raise ToolError("date_time must look like 2026-12-21T09:00") from error
            if starts.tzinfo is None:
                starts = starts.replace(tzinfo=CLINIC_TIME)
            await recorded("book_appointment", token, "nothing was booked")
            try:
                return store.book(doctor_id, starts, patient=patient, booked_by=actor, now=clock())
            except BookingError as error:
                raise ToolError(str(error)) from error

    @mcp.tool()
    async def order_medicine(
        items: Annotated[list[OrderLine], Field(min_length=1, max_length=MAX_ORDER_LINES)],
    ) -> dict:
        """Orders medicine for the person this token belongs to, e.g. [{"name": "paracetamol 500mg (10)",
        "quantity": 2}]. The server prices it; pay the returned total_lkr to the returned payee with pay."""
        async with guarded("order_medicine", {}) as token:
            patient, actor = person_and_actor(token)
            await recorded("order_medicine", token, "nothing was ordered")
            try:
                return store.order(
                    [(line.name, line.quantity) for line in items],
                    patient=patient,
                    ordered_by=actor,
                    now=clock(),
                    repeat_key=idempotency_key.get(),
                )
            except OrderError as error:
                raise ToolError(str(error)) from error

    @mcp.tool()
    async def pay(
        order_id: Annotated[str, Field(max_length=MAX_TEXT)],
        amount: Annotated[int, Field(strict=True, ge=1)],
        payee: Annotated[str, Field(max_length=MAX_TEXT)],
    ) -> dict:
        """Pays one of this person's orders: amount (whole LKR) and payee must be the order's. Needs a payment
        token the person approved on their phone; it works for one payment only."""
        async with guarded("pay", {}) as token:
            patient, actor = person_and_actor(token)
            # Every check that needs no AgentPass comes first: asking AgentPass uses up the one-time approval,
            # so a typo by the AI must not cost the person their approval.
            order = store.find_order(order_id)
            if order is None:
                raise ToolError("No such order")
            if order["patient"] != patient:
                # Answered exactly like a missing order, so nobody learns which order ids exist.
                raise Denied("not_own_order", "No such order")
            if order["status"] != "awaiting_payment":
                raise ToolError("This order is already paid")
            if amount != order["total_lkr"]:
                raise Denied(
                    "amount_mismatch", f"The amount must be the order's total, {order['total_lkr']} LKR"
                )
            if payee != order["payee"]:
                raise Denied("payee_mismatch", f"The payee must be the order's payee, {order['payee']}")
            if (token.claims or {}).get("single_use") is not True:
                raise Denied(
                    "not_single_use", "A payment needs the user's one-time approval on their phone (CIBA)"
                )
            # The approval must be for this very order: checked here first, so a mismatch never spends it.
            mismatch = approved_payment_problem((token.claims or {}).get("authorization_details"), order)
            if mismatch is not None:
                raise mismatch

            answer = await api.introspect(token.token)
            if answer is None:
                raise ToolError("Could not confirm the payment approval with AgentPass; nothing was paid")
            problem = approval_problem(answer, token, settings.resource, settings.authorization_server, order)
            if problem is not None:
                raise problem
            await recorded("pay", token, "nothing was paid; ask the user to approve the payment again")
            try:
                return store.mark_paid(
                    order_id,
                    patient,
                    amount,
                    payee,
                    paid_by=actor,
                    approval=answer["jti"],
                    now=clock(),
                )
            except OrderError as error:
                raise ToolError(str(error)) from error

    @mcp.tool()
    async def get_patient_record(patient_id: Annotated[str, Field(max_length=MAX_TEXT)]) -> dict:
        """The medical record of the person this token belongs to. patient_id must be their own id (the
        token's "sub"); any other id is refused."""
        async with guarded("get_patient_record", {"patient_id": patient_id}) as token:
            patient, _ = person_and_actor(token)
            await recorded("get_patient_record", token, "the record was not opened")
            record = store.record_of(patient)
            if record is None:
                raise ToolError("No record on file for you yet")
            return record

    return mcp


def create_app(
    settings: Settings | None = None,
    verifier: Any = None,
    store: Store | None = None,
    now: Any = None,
    api: Any = None,
):
    """The whole ASGI app: bearer authentication, the gate, then the MCP SDK's Streamable HTTP endpoint."""
    settings = settings or Settings.from_env()
    unknown = sorted(settings.introspect_tools - set(TOOL_SCOPES))
    if unknown:
        raise ValueError(f"INTROSPECT_TOOLS names tools this server does not have: {unknown}")
    store = store or Store(patient_links=dict(settings.patient_links))
    api = api or AgentPassApi(settings)
    mcp = build_server(settings, store, api, now)
    hosts = sorted({"127.0.0.1:*", "localhost:*", "[::1]:*", AnyHttpUrl(settings.public_url).host + ":*"})
    inner = mcp.streamable_http_app(
        stateless_http=True,
        json_response=True,
        host=settings.host,
        transport_security=TransportSecuritySettings(
            allowed_hosts=hosts,
            allowed_origins=[f"http://{host}" for host in hosts] + [f"https://{host}" for host in hosts],
        ),
    )
    gated = McpGate(inner, settings, api)
    with_context = AuthContextMiddleware(gated)
    backend = BearerAuthBackend(
        verifier or AgentPassTokenVerifier(settings), resource_server_url=AnyHttpUrl(settings.resource)
    )
    return AuthenticationMiddleware(with_context, backend=backend)


def main() -> None:
    import uvicorn

    logging.basicConfig(level=logging.INFO)
    settings = Settings.from_env()
    print(f"MediBot MCP server for {settings.resource}, tokens from {settings.authorization_server}")
    problem = authorization_server_problem(settings)
    if problem:
        # Not fatal: AgentPass may simply start after this server.
        logging.getLogger("medibot").warning(problem)
    uvicorn.run(create_app(settings), host=settings.host, port=settings.port)


if __name__ == "__main__":
    main()
