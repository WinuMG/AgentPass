"""AgentPass demo client: a tiny "customer" web app that logs in through AgentPass (Milestone 1).

Authorization code flow with PKCE (S256) and a confidential client, then the access token is verified locally:
ES256 signature against /jwks.json, plus issuer, audience and expiry.

    uv run app.py          # http://localhost:3000 (matches test-app's registered redirect URI)
"""

from __future__ import annotations

import base64
import hashlib
import json
import os
import secrets
import threading
import time
from dataclasses import dataclass
from typing import Any, Protocol
from urllib.parse import urlencode

import httpx
import jwt
from flask import Flask, redirect, render_template_string, request, session

PENDING_LOGIN_TTL_SECONDS = 300


@dataclass(frozen=True)
class Settings:
    agentpass_url: str = "http://localhost:8080"
    issuer: str = "http://localhost:8080"
    client_id: str = "test-app"
    client_secret: str = "test-secret"
    redirect_uri: str = "http://localhost:3000/callback"
    scope: str = "openid profile email"

    @classmethod
    def from_env(cls) -> Settings:
        url = os.environ.get("AGENTPASS_URL", cls.agentpass_url).rstrip("/")
        return cls(
            agentpass_url=url,
            issuer=os.environ.get("AGENTPASS_ISSUER", url),
            client_id=os.environ.get("CLIENT_ID", cls.client_id),
            client_secret=os.environ.get("CLIENT_SECRET", cls.client_secret),
            redirect_uri=os.environ.get("REDIRECT_URI", cls.redirect_uri),
            scope=os.environ.get("SCOPE", cls.scope),
        )


class SigningKeySource(Protocol):
    """What the app needs from jwt.PyJWKClient (a test can pass a fake)."""

    def get_signing_key_from_jwt(self, token: str) -> Any: ...


def b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def make_pkce() -> tuple[str, str]:
    """A random code_verifier (64 chars, RFC 7636 alphabet) and its S256 code_challenge."""
    verifier = secrets.token_urlsafe(48)
    challenge = b64url(hashlib.sha256(verifier.encode("ascii")).digest())
    return verifier, challenge


@dataclass(frozen=True)
class PendingLogin:
    code_verifier: str
    nonce: str
    started: float


class PendingLogins:
    """Logins between the redirect to /authorize and the callback, keyed by state.

    The verifier stays on this server: Flask's session cookie is signed but not encrypted, so it only carries
    the state. Each entry can be taken once and expires after a few minutes.
    """

    def __init__(self, ttl_seconds: float = PENDING_LOGIN_TTL_SECONDS) -> None:
        self._ttl = ttl_seconds
        self._entries: dict[str, PendingLogin] = {}
        self._lock = threading.Lock()

    def put(self, state: str, login: PendingLogin) -> None:
        with self._lock:
            now = time.monotonic()
            self._entries = {s: p for s, p in self._entries.items() if now - p.started < self._ttl}
            self._entries[state] = login

    def take(self, state: str) -> PendingLogin | None:
        with self._lock:
            login = self._entries.pop(state, None)
        if login is None or time.monotonic() - login.started >= self._ttl:
            return None
        return login


class TokenRejected(Exception):
    """The access token failed verification; the message says why."""


def verify_access_token(token: str, keys: SigningKeySource, settings: Settings) -> tuple[dict, dict]:
    """Checks signature (ES256 only), issuer, audience, expiry and token type. Returns (header, claims)."""
    try:
        signing_key = keys.get_signing_key_from_jwt(token)
        claims = jwt.decode(
            token,
            signing_key.key,
            algorithms=["ES256"],  # pinned: never trust the token's own "alg"
            audience=settings.client_id,
            issuer=settings.issuer,
            options={"require": ["exp", "iat", "iss", "aud", "sub", "jti"]},
            leeway=5,
        )
    except jwt.PyJWTError as error:
        raise TokenRejected(f"{type(error).__name__}: {error}") from error
    header = jwt.get_unverified_header(token)  # safe now: the signature over it was just checked
    if header.get("typ") != "at+jwt":
        raise TokenRejected(f"Not an access token (typ={header.get('typ')!r})")
    return header, claims


def create_app(
    settings: Settings | None = None,
    http: httpx.Client | None = None,
    keys: SigningKeySource | None = None,
    pending: PendingLogins | None = None,
) -> Flask:
    settings = settings or Settings.from_env()
    http = http or httpx.Client(timeout=10.0)
    keys = keys or jwt.PyJWKClient(f"{settings.agentpass_url}/jwks.json", cache_keys=True, lifespan=300)
    pending = pending or PendingLogins()

    app = Flask(__name__)
    app.secret_key = os.environ.get("FLASK_SECRET_KEY") or secrets.token_bytes(32)
    app.config.update(
        # Cookies on localhost are shared by every port: pick a name that cannot clash with AgentPass's.
        SESSION_COOKIE_NAME="demo_client_session",
        SESSION_COOKIE_SAMESITE="Lax",
        SESSION_COOKIE_HTTPONLY=True,
    )

    @app.get("/")
    def start_login():
        verifier, challenge = make_pkce()
        state = secrets.token_urlsafe(32)
        nonce = secrets.token_urlsafe(32)
        pending.put(state, PendingLogin(verifier, nonce, time.monotonic()))
        session["oauth_state"] = state
        query = urlencode(
            {
                "response_type": "code",
                "client_id": settings.client_id,
                "redirect_uri": settings.redirect_uri,
                "scope": settings.scope,
                "state": state,
                "nonce": nonce,
                "code_challenge": challenge,
                "code_challenge_method": "S256",
            }
        )
        return redirect(f"{settings.agentpass_url}/authorize?{query}", code=302)

    @app.get("/callback")
    def callback():
        # 1. The answer must belong to the login this browser started (CSRF / login-injection protection).
        expected = session.pop("oauth_state", None)
        state = request.args.get("state", "")
        if not expected or not secrets.compare_digest(state.encode(), expected.encode()):
            return page(error="State mismatch: this answer does not belong to a login started here."), 400
        login = pending.take(expected)
        if login is None:
            return page(error="This login expired or was already used. Start again."), 400

        # 2. AgentPass may answer with an error (for example the user pressed Deny).
        if "error" in request.args:
            message = f"{request.args['error']}: {request.args.get('error_description', '')}"
            return page(error=f"AgentPass refused the login. {message}"), 400
        code = request.args.get("code")
        if not code:
            return page(error="No code in the answer."), 400

        # 3. Swap the code for a token, proving who we are (secret) and that we started the login (verifier).
        try:
            response = http.post(
                f"{settings.agentpass_url}/token",
                data={
                    "grant_type": "authorization_code",
                    "code": code,
                    "redirect_uri": settings.redirect_uri,
                    "code_verifier": login.code_verifier,
                },
                auth=(settings.client_id, settings.client_secret),
                headers={"Accept": "application/json"},
            )
        except httpx.HTTPError as error:
            return page(error=f"Cannot reach the token endpoint: {type(error).__name__}"), 502
        body = response.json() if "json" in response.headers.get("content-type", "") else {}
        if response.status_code != 200 or "access_token" not in body:
            reason = f"{body.get('error', response.status_code)}: {body.get('error_description', '')}"
            return page(error=f"The token request failed. {reason}"), 502

        # 4. Check the token ourselves, like any API receiving it would.
        token = body["access_token"]
        try:
            header, claims = verify_access_token(token, keys, settings)
        except TokenRejected as rejected:
            return page(error=f"Signature or claims NOT valid. {rejected}"), 502
        return page(token_response=body, header=header, claims=claims)

    def page(**context: Any) -> str:
        return render_template_string(PAGE, settings=settings, json=json, time=time, **context)

    return app


PAGE = """<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>Demo client · AgentPass</title>
  <style>
    body { font: 16px/1.5 system-ui, sans-serif; max-width: 760px; margin: 40px auto; padding: 0 16px;
           color: #1f2933; }
    .ok { background: #e3f9e5; color: #0e5a1b; padding: 12px 16px; border-radius: 8px; font-weight: 600; }
    .bad { background: #fde8e8; color: #8a1c1c; padding: 12px 16px; border-radius: 8px; }
    table { border-collapse: collapse; width: 100%; margin-top: 16px; }
    th, td { text-align: left; padding: 6px 8px; border-bottom: 1px solid #e4e7eb; vertical-align: top; }
    th { width: 140px; color: #52606d; font-weight: 500; }
    code, pre { font: 13px ui-monospace, monospace; word-break: break-all; white-space: pre-wrap; }
    a { color: #3b5bdb; }
  </style>
</head>
<body>
  <h1>Demo client</h1>
  {% if error %}
    <p class="bad">{{ error }}</p>
  {% else %}
    <p class="ok">Signature valid</p>
    <p>Logged in through AgentPass. User id: <strong id="user-id">{{ claims.sub }}</strong></p>
    <table>
      <tr><th>Algorithm / kid</th><td><code>{{ header.alg }} / {{ header.kid }}</code></td></tr>
      <tr><th>Issuer</th><td><code>{{ claims.iss }}</code></td></tr>
      <tr><th>Audience</th><td><code>{{ claims.aud }}</code></td></tr>
      <tr><th>Scopes</th><td><code>{{ claims.scope }}</code></td></tr>
      <tr><th>Expires</th><td>{{ time.strftime('%Y-%m-%d %H:%M:%S UTC', time.gmtime(claims.exp)) }}
        ({{ token_response.expires_in }} s token)</td></tr>
    </table>
    <h2>All claims</h2>
    <pre>{{ json.dumps(claims, indent=2, sort_keys=True) }}</pre>
  {% endif %}
  <p><a href="/">Log in again</a></p>
</body>
</html>
"""


if __name__ == "__main__":
    port = int(os.environ.get("PORT", "3000"))
    create_app().run(host="127.0.0.1", port=port, debug=False)
