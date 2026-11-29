"""MediBot MCP server: the "tool shop". It accepts AgentPass tokens but never makes any.

    uv run python server.py        # http://localhost:8000/mcp (Streamable HTTP)

Every request to /mcp is checked before any tool runs (auth.py, gate.py): signed by AgentPass, for this server
("aud"), not expired, and carrying the scope of each tool it calls. Each tool checks its scope again, and uses
the token's "sub" (the person) and "act.sub" (the AI agent acting for them). Clients without a token get a 401
that points to GET /.well-known/oauth-protected-resource, which says where to get one (RFC 9728).
"""

from __future__ import annotations

import logging
from datetime import UTC, datetime
from typing import Any

from mcp.server.auth.middleware.auth_context import AuthContextMiddleware, get_access_token
from mcp.server.auth.middleware.bearer_auth import BearerAuthBackend
from mcp.server.mcpserver import MCPServer
from mcp.server.mcpserver.exceptions import ToolError
from mcp.server.transport_security import TransportSecuritySettings
from pydantic import AnyHttpUrl
from starlette.middleware.authentication import AuthenticationMiddleware
from starlette.requests import Request
from starlette.responses import JSONResponse

from auth import AgentPassTokenVerifier, person_and_actor
from data import CLINIC_TIME, BookingError, Store
from gate import McpGate
from scopes import is_allowed, protected_resource_metadata
from settings import Settings

MAX_TEXT = 100


def require(tool: str):
    """This request's token, if it may use this tool. The gate checked already; this holds even without it."""
    token = get_access_token()
    if token is None:
        raise ToolError("Not authenticated")
    if not is_allowed(tool, " ".join(token.scopes)):
        raise ToolError(f"This token may not use {tool}")
    return token


def build_server(settings: Settings, store: Store, now: Any = None) -> MCPServer:
    """The MCP server with its tools. `now` lets tests fix the clock."""
    clock = now or (lambda: datetime.now(UTC))
    mcp = MCPServer(
        "MediBot",
        instructions="Find doctors and book appointments for the person whose AgentPass token you hold.",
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
        require("search_doctors")
        if specialty is not None and len(specialty) > MAX_TEXT:
            raise ToolError("specialty is too long")
        day = None
        if date is not None:
            try:
                day = datetime.strptime(date, "%Y-%m-%d").replace(tzinfo=CLINIC_TIME)
            except ValueError as error:
                raise ToolError("date must look like 2026-12-20") from error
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
        token = require("book_appointment")
        patient, actor = person_and_actor(token)
        if patient is None:
            # A program's own token: there is no person to book for.
            raise ToolError("A person must be behind this token: book with a token that acts for the patient")
        if len(doctor_id) > MAX_TEXT or len(date_time) > MAX_TEXT:
            raise ToolError("doctor_id or date_time is too long")
        try:
            starts = datetime.fromisoformat(date_time)
        except ValueError as error:
            raise ToolError("date_time must look like 2026-12-21T09:00") from error
        if starts.tzinfo is None:
            starts = starts.replace(tzinfo=CLINIC_TIME)
        try:
            return store.book(doctor_id, starts, patient=patient, booked_by=actor, now=clock())
        except BookingError as error:
            raise ToolError(str(error)) from error

    return mcp


def create_app(
    settings: Settings | None = None, verifier: Any = None, store: Store | None = None, now: Any = None
):
    """The whole ASGI app: bearer authentication, the gate, then the MCP SDK's Streamable HTTP endpoint."""
    settings = settings or Settings.from_env()
    store = store or Store()
    mcp = build_server(settings, store, now)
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
    gated = McpGate(inner, settings)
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
    uvicorn.run(create_app(settings), host=settings.host, port=settings.port)


if __name__ == "__main__":
    main()
