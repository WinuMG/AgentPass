"""Small helpers shared by scripts/seed_demo.py and tests/e2e: talk to AgentPass like its React pages do, and to the
MediBot tool server like MediBot does.

- Browser: one person's browser. It keeps the session cookie and sends the CSRF token back as X-XSRF-TOKEN, which
  is what every POST to the page API needs (GET /api/auth/csrf sets the XSRF-TOKEN cookie; logging in changes it).
- tool_call(): one MCP tools/call over Streamable HTTP with a Bearer token.
- SeedState: what seed_demo.py created (accounts, the admin's 2-step secret, MediBot's client secret), saved to
  scripts/.demo-seed.json, which git ignores.
"""

from __future__ import annotations

import base64
import hashlib
import json
import secrets
import time
from dataclasses import asdict, dataclass, field
from pathlib import Path
from typing import Any
from urllib.parse import parse_qs, urlencode, urlparse

import httpx
import pyotp

ROOT = Path(__file__).resolve().parent.parent
SEED_FILE = ROOT / "scripts" / ".demo-seed.json"

RESOURCE = "https://mcp.medibot.local"
MEDIBOT_REDIRECT = "http://localhost:3001/callback"
TOKEN_EXCHANGE = "urn:ietf:params:oauth:grant-type:token-exchange"
ACCESS_TOKEN_TYPE = "urn:ietf:params:oauth:token-type:access_token"
CIBA_GRANT = "urn:openid:params:grant-type:ciba"


class DemoError(Exception):
    """A step that cannot go on; the message says what to do."""


@dataclass
class Account:
    email: str
    password: str
    user_id: str = ""


@dataclass
class SeedState:
    issuer: str
    kasun: Account
    nimal: Account
    admin: Account
    admin_totp_secret: str = ""
    # Their login needs a 2-step code too, like every login to the console.
    developer: Account | None = None
    developer_totp_secret: str = ""
    auditor: Account | None = None
    auditor_totp_secret: str = ""
    agent_id: str = ""
    agent_client_id: str = ""
    agent_client_secret: str = ""
    extra: dict[str, Any] = field(default_factory=dict)

    def save(self, path: Path = SEED_FILE) -> None:
        path.write_text(json.dumps(asdict(self), indent=2) + "\n", encoding="utf-8")

    @classmethod
    def load(cls, path: Path = SEED_FILE) -> SeedState:
        if not path.exists():
            raise DemoError(f"{path.relative_to(ROOT)} is missing: run `uv run python scripts/seed_demo.py` first")
        data = json.loads(path.read_text(encoding="utf-8"))
        people = ("kasun", "nimal", "admin", "developer", "auditor")
        accounts = {name: Account(**data.pop(name)) for name in people if data.get(name)}
        return cls(**data, **accounts)


def body_of(response: httpx.Response) -> dict[str, Any]:
    try:
        body = response.json()
    except ValueError:
        return {}
    return body if isinstance(body, dict) else {}


def problem(response: httpx.Response) -> str:
    """The page API's {"code", "message"} or OAuth's {"error", "error_description"}, for a message."""
    body = body_of(response)
    code = body.get("code") or body.get("error") or f"HTTP {response.status_code}"
    text = body.get("message") or body.get("error_description") or ""
    return f"{code}: {text}" if text else str(code)


def pkce_pair() -> tuple[str, str]:
    verifier = secrets.token_urlsafe(64)
    digest = hashlib.sha256(verifier.encode("ascii")).digest()
    return verifier, base64.urlsafe_b64encode(digest).rstrip(b"=").decode("ascii")


def query_of(url: str) -> dict[str, str]:
    return {name: values[0] for name, values in parse_qs(urlparse(url).query).items()}


class Browser:
    """One person's browser on AgentPass (cookies kept, no redirects followed)."""

    def __init__(self, issuer: str) -> None:
        self.issuer = issuer.rstrip("/")
        self.http = httpx.Client(base_url=self.issuer, timeout=15.0, follow_redirects=False)

    def close(self) -> None:
        self.http.close()

    def __enter__(self) -> Browser:
        return self

    def __exit__(self, *_: object) -> None:
        self.close()

    def csrf(self) -> dict[str, str]:
        token = self.http.cookies.get("XSRF-TOKEN")
        if token is None:
            self.http.get("/api/auth/csrf").raise_for_status()
            token = self.http.cookies.get("XSRF-TOKEN")
        if token is None:
            raise DemoError("AgentPass set no XSRF-TOKEN cookie")
        return {"X-XSRF-TOKEN": token}

    def post(self, path: str, body: Any = None) -> httpx.Response:
        return self.http.post(path, json=body, headers=self.csrf())

    def put(self, path: str, body: Any) -> httpx.Response:
        return self.http.put(path, json=body, headers=self.csrf())

    def signup(self, account: Account) -> bool:
        """True when the account was made now, False when it already existed."""
        response = self.post(
            "/api/auth/signup",
            {"email": account.email, "password": account.password, "confirmPassword": account.password},
        )
        if response.status_code == 201:
            return True
        if response.status_code == 409:
            return False
        raise DemoError(f"signing up {account.email} failed: {problem(response)}")

    def login(self, account: Account, totp_secret: str = "") -> str:
        """Logs in with the password (and a 2-step code when the account has one); returns where to go next."""
        # Logging in gives a new CSRF token: forget the old one.
        self.http.cookies.delete("XSRF-TOKEN")
        response = self.post("/api/auth/login", {"email": account.email, "password": account.password})
        if response.status_code != 200:
            raise DemoError(f"login as {account.email} failed: {problem(response)}")
        following = str(body_of(response).get("next", ""))
        self.http.cookies.delete("XSRF-TOKEN")
        if following != "/mfa":
            return following
        if not totp_secret:
            raise DemoError(f"{account.email} has 2-step login on, but no secret is saved for it")
        return self._second_step(totp_secret)

    def _second_step(self, totp_secret: str) -> str:
        totp = pyotp.TOTP(totp_secret)
        for _ in range(2):
            response = self.post("/api/auth/mfa/totp", {"code": totp.now()})
            if response.status_code == 200:
                self.http.cookies.delete("XSRF-TOKEN")
                return str(body_of(response).get("next", ""))
            if body_of(response).get("code") != "invalid_code":
                break
            # Each code works once (V5 totp_last_step): one used a moment ago means waiting for the next one.
            time.sleep(totp.interval - time.time() % totp.interval + 1)
        raise DemoError(f"the 2-step code was refused: {problem(response)}")

    def turn_on_totp(self) -> str:
        """Turns on 2-step login for the logged-in account; returns its secret. The session counts as a strong
        (password + code) login afterwards, which the admin API needs."""
        started = self.post("/api/account/totp/start")
        if started.status_code != 200:
            raise DemoError(f"turning on 2-step login failed: {problem(started)}")
        secret = str(body_of(started)["secret"]).replace(" ", "")
        confirmed = self.post("/api/account/totp/confirm", {"code": pyotp.TOTP(secret).now()})
        if confirmed.status_code != 200:
            raise DemoError(f"confirming 2-step login failed: {problem(confirmed)}")
        return secret

    def admin_get(self, path: str, **params: str) -> Any:
        response = self.http.get(path, params=params)
        if response.status_code != 200:
            raise DemoError(f"GET {path} failed: {problem(response)}")
        return response.json()

    def user_id(self, email: str) -> str:
        page = self.admin_get("/admin/api/users", search=email)
        for user in page.get("items", []):
            if user.get("email", "").lower() == email.lower():
                return str(user["id"])
        raise DemoError(f"no account {email}")


def authorize_agent(browser: Browser, client_id: str, scope: str, duration: str = "1h") -> tuple[str, str, bool]:
    """MediBot's login for the person logged in to `browser`: /authorize with PKCE, then the agent consent page
    (allowed for `duration`) unless a consent already covers it. Returns (code, PKCE verifier, consent page shown)."""
    verifier, challenge = pkce_pair()
    state, nonce = secrets.token_urlsafe(16), secrets.token_urlsafe(16)
    query = urlencode(
        {
            "response_type": "code",
            "client_id": client_id,
            "redirect_uri": MEDIBOT_REDIRECT,
            "scope": scope,
            "state": state,
            "nonce": nonce,
            "code_challenge": challenge,
            "code_challenge_method": "S256",
        }
    )
    location = browser.http.get(f"/authorize?{query}").headers.get("location", "")
    asked = location == "/consent"
    if asked:
        page = browser.http.get("/api/consent")
        view = body_of(page)
        if page.status_code != 200 or view.get("kind") != "agent":
            raise DemoError(f"the agent consent page did not appear: {problem(page)}")
        decided = browser.post(
            "/api/consent", {"requestId": view["requestId"], "decision": "allow", "duration": duration}
        )
        if decided.status_code != 200:
            raise DemoError(f"allowing the agent failed: {problem(decided)}")
        location = str(body_of(decided).get("redirect", ""))
    if not location.startswith(MEDIBOT_REDIRECT):
        raise DemoError(f"/authorize did not come back to MediBot: {location!r}")
    answer = query_of(location)
    if answer.get("state") != state or answer.get("iss") != browser.issuer:
        raise DemoError("state or iss in MediBot's callback do not match")
    if "code" not in answer:
        raise DemoError(f"no code: {answer.get('error')} {answer.get('error_description', '')}")
    return answer["code"], verifier, asked


def token(http: httpx.Client, issuer: str, auth: tuple[str, str], form: dict[str, str]) -> dict[str, Any]:
    response = http.post(f"{issuer}/token", data=form, auth=auth)
    body = body_of(response)
    if response.status_code != 200 or "access_token" not in body:
        raise DemoError(f"/token ({form['grant_type']}) refused: {problem(response)}")
    return body


def tool_call(http: httpx.Client, mcp_url: str, bearer: str, tool: str, arguments: dict[str, Any]) -> httpx.Response:
    """One MCP tools/call over Streamable HTTP. The HTTP answer is returned as is: a 401 or 403 comes from the
    tool server's gate, a refusal inside the tool is a 200 with isError (see tool_result)."""
    return http.post(
        mcp_url,
        json={"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": tool, "arguments": arguments}},
        headers={"Authorization": f"Bearer {bearer}", "Accept": "application/json, text/event-stream"},
    )


def tool_result(response: httpx.Response) -> Any:
    """What a successful tool call answered (a dict or a list). Raises DemoError for a refusal."""
    if response.status_code != 200:
        raise DemoError(f"the tool server answered HTTP {response.status_code}: {response.text[:200]}")
    result = body_of(response).get("result", {})
    texts = [part.get("text", "") for part in result.get("content", []) if part.get("type") == "text"]
    if result.get("isError"):
        raise DemoError(f"the tool refused: {' '.join(texts)}")
    structured = result.get("structuredContent")
    if structured is not None:
        return structured["result"] if isinstance(structured, dict) and set(structured) == {"result"} else structured
    if len(texts) == 1:
        return json.loads(texts[0])
    return [json.loads(text) for text in texts]
