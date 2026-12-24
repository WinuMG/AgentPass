"""The MediBot web app (Day 44): Kasun logs in through AgentPass, then chats with MediBot.

    GET  /          the chat page; not logged in (or the 15-minute login is over) -> /login
    GET  /login     -> AgentPass /authorize (code + PKCE S256, state, nonce). First time: the agent consent page.
    GET  /callback  checks state and iss, swaps the code for tokens, checks them, starts a fresh session
    GET  /api/me    who is logged in, and the CSRF token the page sends back with every POST
    POST /chat      one message -> a stream of JSON lines: {"type": "notice" | "answer" | "error" | "login_required"}
    POST /logout    ends the session here

Tokens never reach the browser: it only holds a random session id (HttpOnly cookie). POSTs need the CSRF token
and an Origin header from this site. Pages get a strict Content-Security-Policy (no inline scripts), and the chat
page shows MediBot's words as plain text, never as HTML.

AgentPass gives agents no refresh token, so the login lasts 15 minutes. After that the page goes to /login again;
while the consent is in force AgentPass answers straight away, without asking Kasun.
"""

from __future__ import annotations

import asyncio
import html
import json
import logging
import secrets
import threading
import time
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Any
from urllib.parse import urlsplit

import httpx
from langchain_core.language_models import BaseChatModel
from langchain_core.messages import AIMessage, HumanMessage
from langgraph.checkpoint.memory import InMemorySaver
from langgraph.errors import GraphRecursionError
from starlette.applications import Starlette
from starlette.requests import Request
from starlette.responses import FileResponse, HTMLResponse, JSONResponse, RedirectResponse, Response, StreamingResponse
from starlette.routing import Mount, Route
from starlette.staticfiles import StaticFiles

from medibot import RECURSION_LIMIT, build_graph, make_model
from oauth import AgentPass, AgentPassError, PendingLogin, PendingLogins, TokenRejected, make_pkce
from sessions import Session, SessionStore
from settings import Settings
from tokens import LoginRequired, TokenError, Tokens
from tools import MediBotTools, current_notify, current_session, current_turn

LOG = logging.getLogger("medibot.web")
STATIC = Path(__file__).parent / "static"
COOKIE = "medibot_session"
MAX_MESSAGE_CHARS = 2000
MAX_BODY_BYTES = 16 * 1024
# Each /login makes a session and a pending login, so one address may start only so many per minute.
LOGIN_STARTS_PER_MINUTE = 20

SECURITY_HEADERS = {
    "Content-Security-Policy": (
        "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self'; connect-src 'self'; "
        "frame-ancestors 'none'; base-uri 'none'; form-action 'self'"
    ),
    "X-Content-Type-Options": "nosniff",
    "X-Frame-Options": "DENY",
    # The callback URL holds the one-time code: never send it on as a Referer.
    "Referrer-Policy": "no-referrer",
    "Cache-Control": "no-store",
}


class LoginStarts:
    """How many logins each client address started in the current minute (a fixed window, in memory). Old windows
    are dropped as new ones start, so the table stays small."""

    def __init__(self, per_minute: int = LOGIN_STARTS_PER_MINUTE, clock: Any = time.monotonic) -> None:
        self._per_minute = per_minute
        self._clock = clock
        self._windows: dict[str, tuple[float, int]] = {}
        self._lock = threading.Lock()

    def allow(self, address: str) -> bool:
        now = self._clock()
        with self._lock:
            if len(self._windows) > 10_000:
                self._windows = {a: w for a, w in self._windows.items() if now - w[0] < 60}
            started, count = self._windows.get(address, (now, 0))
            if now - started >= 60:
                started, count = now, 0
            self._windows[address] = (started, count + 1)
            return count < self._per_minute


class MediBot:
    """Everything one running app needs, shared by the routes."""

    def __init__(self, settings: Settings, http: httpx.AsyncClient, model: BaseChatModel) -> None:
        self.settings = settings
        self.agentpass = AgentPass(settings, http)
        self.tokens = Tokens(self.agentpass)
        self.tools = MediBotTools(self.agentpass, self.tokens, settings.mcp_url)
        self.model = model
        self.sessions = SessionStore()
        self.pending = PendingLogins()
        self.login_starts = LoginStarts()
        self.checkpointer = InMemorySaver()
        self._graph: Any = None
        self._graph_lock = asyncio.Lock()
        parts = urlsplit(settings.redirect_uri)
        self.origin = f"{parts.scheme}://{parts.netloc}"

    async def graph(self, session: Session) -> Any:
        async with self._graph_lock:
            if self._graph is None:
                self._graph = build_graph(self.model, await self.tools.tools(session), self.checkpointer)
            return self._graph


def create_app(
    settings: Settings | None = None,
    http: httpx.AsyncClient | None = None,
    model: BaseChatModel | None = None,
) -> Starlette:
    settings = settings or Settings.from_env()
    own_http = http is None
    http = http or httpx.AsyncClient(timeout=10.0, follow_redirects=False)
    bot = MediBot(settings, http, model or make_model(settings))

    def session_of(request: Request) -> Session | None:
        return bot.sessions.get(request.cookies.get(COOKIE))

    def with_cookie(response: Response, session: Session) -> Response:
        response.set_cookie(
            COOKIE,
            session.id,
            httponly=True,
            samesite="lax",  # sent on the top-level redirect back from AgentPass, not on cross-site POSTs
            secure=settings.secure_cookies,
            path="/",
        )
        return response

    def post_allowed(request: Request, session: Session) -> bool:
        """CSRF: the token from /api/me in a header, and the request must come from this site."""
        if request.headers.get("origin") != bot.origin:
            return False
        sent = request.headers.get("x-csrf-token", "")
        return secrets.compare_digest(sent.encode(), session.csrf.encode())

    def elsewhere(request: Request) -> Response | None:
        """The page was opened under another name for this server, such as http://127.0.0.1:3001 when the
        redirect URI says http://localhost:3001. A cookie belongs to one host name, so a login started there would
        come back to a browser with no session (and chat POSTs would fail the Origin check): go to the right name
        first. The target is our own configured origin, never anything from the request."""
        if f"{request.url.scheme}://{request.url.netloc}" == bot.origin:
            return None
        return RedirectResponse(bot.origin + request.url.path, status_code=303)

    async def home(request: Request) -> Response:
        if (moved := elsewhere(request)) is not None:
            return moved
        session = session_of(request)
        if session is None or not session.logged_in():
            return RedirectResponse("/login", status_code=303)
        return FileResponse(STATIC / "index.html", media_type="text/html")

    async def login(request: Request) -> Response:
        if (moved := elsewhere(request)) is not None:
            return moved
        address = request.client.host if request.client else "unknown"
        if not bot.login_starts.allow(address):
            return error_page("Too many login attempts from here. Wait a minute and try again.", 429)
        session = session_of(request) or bot.sessions.create()
        verifier, challenge = make_pkce()
        state, nonce = secrets.token_urlsafe(32), secrets.token_urlsafe(32)
        try:
            url = await bot.agentpass.authorization_url(state, nonce, challenge)
        except AgentPassError as error:
            LOG.warning("login could not start: %s", error.error)
            return error_page("AgentPass could not be reached. Try again in a moment.", 502)
        bot.pending.put(state, PendingLogin(verifier, nonce, time.monotonic()))
        session.oauth_state = state
        return with_cookie(RedirectResponse(url, status_code=303), session)

    async def callback(request: Request) -> Response:
        session = session_of(request)
        expected = session.oauth_state if session else None
        state = request.query_params.get("state", "")
        # 1. The answer must belong to a login this browser started (stops forged callbacks / login CSRF).
        if session is None or not expected or not secrets.compare_digest(state.encode(), expected.encode()):
            return error_page("This login answer does not belong to a login started here.", 400, retry=True)
        session.oauth_state = None
        pending = bot.pending.take(expected)
        if pending is None:
            return error_page("This login expired or was already used.", 400, retry=True)
        # 2. RFC 9207: the answer must come from our AgentPass (no mix-up with another server).
        if request.query_params.get("iss") != settings.issuer:
            return error_page("This login answer did not come from the expected AgentPass.", 400, retry=True)
        if "error" in request.query_params:
            if request.query_params["error"] == "access_denied":
                return error_page("You did not allow MediBot. Nothing was shared.", 403, retry=True)
            return error_page(f"AgentPass refused the login ({request.query_params['error']}).", 400, retry=True)
        code = request.query_params.get("code")
        if not code:
            return error_page("The login answer has no code.", 400, retry=True)
        # 3. Code -> tokens, then our own checks of both tokens.
        try:
            login_result = await bot.agentpass.finish_login(code, pending)
        except TokenRejected as rejected:
            LOG.warning("login token rejected: %s", rejected.description)
            return error_page("AgentPass's answer did not pass MediBot's checks.", 502, retry=True)
        except AgentPassError as error:
            LOG.warning("login failed: %s", error.error)
            return error_page(f"The login could not be finished ({error.error}).", 502, retry=True)
        # 4. A fresh session id for the logged-in person (no session fixation).
        fresh = bot.sessions.start_login(session, login_result)
        LOG.info("login sub=%s", login_result.sub)
        return with_cookie(RedirectResponse("/", status_code=303), fresh)

    async def me(request: Request) -> Response:
        session = session_of(request)
        if session is None or not session.logged_in() or session.login is None:
            return JSONResponse({"error": "login_required"}, status_code=401)
        return JSONResponse({"email": session.login.email, "csrf": session.csrf})

    async def chat(request: Request) -> Response:
        session = session_of(request)
        if session is None or not session.logged_in() or session.login is None:
            return JSONResponse({"error": "login_required"}, status_code=401)
        if not post_allowed(request, session):
            return JSONResponse({"error": "forbidden"}, status_code=403)
        message = await read_message(request)
        if message is None:
            problem = f"Send a message of 1 to {MAX_MESSAGE_CHARS} characters as JSON"
            return JSONResponse({"error": problem}, status_code=400)
        if session.busy.locked():
            return JSONResponse({"error": "MediBot is still answering your last message"}, status_code=429)
        return StreamingResponse(answer_stream(session, message), media_type="application/x-ndjson")

    async def answer_stream(session: Session, message: str):
        queue: asyncio.Queue[dict | None] = asyncio.Queue()

        async def run_agent() -> None:
            current_session.set(session)
            current_turn.set(secrets.token_hex(16))
            current_notify.set(lambda text: queue.put_nowait({"type": "notice", "text": text}))
            try:
                graph = await bot.graph(session)
                config = {
                    "configurable": {"thread_id": session.thread_id, "patient_id": session.login.sub},
                    "recursion_limit": RECURSION_LIMIT,
                }
                result = await graph.ainvoke({"messages": [HumanMessage(message)]}, config)
                queue.put_nowait({"type": "answer", "text": last_answer(result)})
            except LoginRequired:
                session.delegated.clear()
                queue.put_nowait({"type": "login_required"})
            except TokenError as error:
                queue.put_nowait({"type": "error", "text": str(error)})
            except GraphRecursionError:
                queue.put_nowait({"type": "error", "text": "That took too many steps. Please ask more simply."})
            except Exception:
                LOG.exception("chat failed")
                queue.put_nowait({"type": "error", "text": "MediBot could not answer right now. Please try again."})
            finally:
                queue.put_nowait(None)

        async with session.busy:
            task = asyncio.create_task(run_agent())
            try:
                while (item := await queue.get()) is not None:
                    yield json.dumps(item) + "\n"
            finally:
                if not task.done():
                    task.cancel()

    async def logout(request: Request) -> Response:
        session = session_of(request)
        if session is not None:
            if not post_allowed(request, session):
                return JSONResponse({"error": "forbidden"}, status_code=403)
            bot.sessions.delete(session.id)
        response = JSONResponse({"logged_out": True})
        response.delete_cookie(COOKIE, path="/")
        return response

    @asynccontextmanager
    async def lifespan(_: Starlette):
        yield
        if own_http:
            await http.aclose()

    app = Starlette(
        routes=[
            Route("/", home),
            Route("/login", login),
            Route("/callback", callback),
            Route("/api/me", me),
            Route("/chat", chat, methods=["POST"]),
            Route("/logout", logout, methods=["POST"]),
            Mount("/static", StaticFiles(directory=STATIC), name="static"),
        ],
        lifespan=lifespan,
    )

    app.state.bot = bot
    app.add_middleware(SecurityHeaders)
    return app


class SecurityHeaders:
    """Adds SECURITY_HEADERS to every response that does not set them itself (plain ASGI, so streams pass
    through untouched)."""

    def __init__(self, app: Any) -> None:
        self.app = app

    async def __call__(self, scope: dict, receive: Any, send: Any) -> None:
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return

        async def send_with_headers(message: dict) -> None:
            if message["type"] == "http.response.start":
                present = {name.lower() for name, _ in message.get("headers", [])}
                extra = [
                    (name.lower().encode(), value.encode())
                    for name, value in SECURITY_HEADERS.items()
                    if name.lower().encode() not in present
                ]
                message = {**message, "headers": [*message.get("headers", []), *extra]}
            await send(message)

        await self.app(scope, receive, send_with_headers)


async def read_message(request: Request) -> str | None:
    if request.headers.get("content-type", "").split(";")[0].strip() != "application/json":
        return None
    body = b""
    async for chunk in request.stream():
        body += chunk
        if len(body) > MAX_BODY_BYTES:
            return None
    try:
        payload = json.loads(body)
    except ValueError:
        return None
    message = payload.get("message") if isinstance(payload, dict) else None
    if not isinstance(message, str) or not message.strip() or len(message) > MAX_MESSAGE_CHARS:
        return None
    return message.strip()


def last_answer(result: dict) -> str:
    for message in reversed(result.get("messages", [])):
        if isinstance(message, AIMessage) and not message.tool_calls:
            return message.text or "(no answer)"
    return "(no answer)"


def error_page(text: str, status: int, retry: bool = False) -> HTMLResponse:
    link = '<p><a href="/login">Log in again</a></p>' if retry else ""
    page = (
        '<!doctype html><html lang="en"><head><meta charset="utf-8"><title>MediBot</title>'
        '<link rel="stylesheet" href="/static/chat.css"></head><body><main class="notice-page">'
        f"<h1>MediBot</h1><p>{html.escape(text)}</p>{link}</main></body></html>"
    )
    return HTMLResponse(page, status_code=status)


def run() -> None:
    import uvicorn
    from dotenv import load_dotenv

    load_dotenv()
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    # httpx logs every URL at INFO; uvicorn's access log would print /callback?code=... Neither is needed.
    logging.getLogger("httpx").setLevel(logging.WARNING)
    settings = Settings.from_env()
    if not settings.gemini_api_key:
        raise SystemExit("GEMINI_API_KEY is missing (see .env.example)")
    print(f"MediBot on http://{settings.host}:{settings.port}  (AgentPass {settings.issuer}, tools {settings.mcp_url})")
    uvicorn.run(create_app(settings), host=settings.host, port=settings.port, access_log=False)
