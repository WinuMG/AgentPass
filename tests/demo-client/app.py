"""AgentPass demo client: a tiny "customer" web app that logs in through AgentPass.

Only the issuer is configured; every endpoint comes from /.well-known/openid-configuration. The flow is the
authorization code flow with PKCE (S256) and a confidential client. Then everything is checked locally:

- the access token: ES256 signature from jwks_uri, iss, aud, exp, typ at+jwt;
- the ID token: ES256 signature, iss, aud, exp, typ JWT, the nonce sent at the start, at_hash;
- /userinfo with the access token, and the same sub in all three (OIDC Core 5.3.2).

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
METADATA_TTL_SECONDS = 300  # the server sends Cache-Control: max-age=300


@dataclass(frozen=True)
class Settings:
    issuer: str = "http://localhost:8080"
    client_id: str = "test-app"
    client_secret: str = "test-secret"
    redirect_uri: str = "http://localhost:3000/callback"
    scope: str = "openid profile email"

    @classmethod
    def from_env(cls) -> Settings:
        return cls(
            issuer=os.environ.get("AGENTPASS_ISSUER", cls.issuer),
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


class LoginFailed(Exception):
    """A check failed; the message says which one and is shown on the page."""


class TokenRejected(LoginFailed):
    """A token failed verification."""


# Discovery


@dataclass(frozen=True)
class ProviderMetadata:
    issuer: str
    authorization_endpoint: str
    token_endpoint: str
    userinfo_endpoint: str
    jwks_uri: str


def fetch_metadata(http: httpx.Client, issuer: str) -> ProviderMetadata:
    """Reads the discovery document and checks it really describes the configured issuer."""
    try:
        response = http.get(
            f"{issuer}/.well-known/openid-configuration", headers={"Accept": "application/json"}
        )
        response.raise_for_status()
        document = response.json()
    except (httpx.HTTPError, ValueError) as error:
        raise LoginFailed(f"Cannot read the discovery document: {type(error).__name__}") from error
    # OIDC Discovery 4.3: the issuer in the document must be exactly the one we asked for.
    if document.get("issuer") != issuer:
        raise LoginFailed(f"Discovery issuer {document.get('issuer')!r} is not the configured {issuer!r}")
    keys = ("authorization_endpoint", "token_endpoint", "userinfo_endpoint", "jwks_uri")
    missing = [key for key in keys if not document.get(key)]
    if missing:
        raise LoginFailed(f"Discovery document lacks {', '.join(missing)}")
    if "S256" not in document.get("code_challenge_methods_supported", []):
        raise LoginFailed("The server does not support PKCE S256")
    return ProviderMetadata(issuer, *(document[key] for key in keys))


class MetadataCache:
    """The discovery document, fetched once and refreshed after METADATA_TTL_SECONDS."""

    def __init__(self, http: httpx.Client, issuer: str, fixed: ProviderMetadata | None = None) -> None:
        self._http = http
        self._issuer = issuer
        self._value = fixed
        self._fetched = time.monotonic() if fixed else 0.0
        self._fixed = fixed is not None
        self._lock = threading.Lock()

    def get(self) -> ProviderMetadata:
        with self._lock:
            stale = time.monotonic() - self._fetched >= METADATA_TTL_SECONDS
            if self._value is None or (stale and not self._fixed):
                self._value = fetch_metadata(self._http, self._issuer)
                self._fetched = time.monotonic()
            return self._value


# Logins in progress


@dataclass(frozen=True)
class PendingLogin:
    code_verifier: str
    nonce: str
    started: float


class PendingLogins:
    """Logins between the redirect to /authorize and the callback, keyed by state.

    The verifier and nonce stay on this server: Flask's session cookie is signed but not encrypted, so it only
    carries the state. Each entry can be taken once and expires after a few minutes.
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


# Token checks


def _decode(token: str, keys: SigningKeySource, settings: Settings, expected_typ: str, required: list[str]):
    try:
        signing_key = keys.get_signing_key_from_jwt(token)
        claims = jwt.decode(
            token,
            signing_key.key,
            algorithms=["ES256"],  # pinned: never trust the token's own "alg"
            audience=settings.client_id,
            issuer=settings.issuer,
            options={"require": required},
            leeway=5,
        )
    except jwt.PyJWTError as error:
        raise TokenRejected(f"{type(error).__name__}: {error}") from error
    header = jwt.get_unverified_header(token)  # safe now: the signature over it was just checked
    if header.get("typ") != expected_typ:
        raise TokenRejected(f"Expected typ {expected_typ!r}, got {header.get('typ')!r}")
    return header, claims


def verify_access_token(token: str, keys: SigningKeySource, settings: Settings) -> tuple[dict, dict]:
    """Checks signature (ES256 only), issuer, audience, expiry and token type. Returns (header, claims)."""
    return _decode(token, keys, settings, "at+jwt", ["exp", "iat", "iss", "aud", "sub", "jti"])


def at_hash(access_token: str) -> str:
    """OIDC Core 3.1.3.6: left half of SHA-256 of the access token, Base64-URL."""
    digest = hashlib.sha256(access_token.encode("ascii")).digest()
    return b64url(digest[: len(digest) // 2])


def verify_id_token(
    token: str, keys: SigningKeySource, settings: Settings, expected_nonce: str, access_token: str
) -> tuple[dict, dict]:
    """OIDC Core 3.1.3.7: signature, iss, aud, exp, typ, the nonce we sent, and at_hash."""
    header, claims = _decode(token, keys, settings, "JWT", ["exp", "iat", "iss", "aud", "sub"])
    nonce = claims.get("nonce")
    if not isinstance(nonce, str) or not secrets.compare_digest(nonce.encode(), expected_nonce.encode()):
        raise TokenRejected("The nonce in the ID token is not the one this login sent (replayed token?)")
    if "at_hash" in claims and claims["at_hash"] != at_hash(access_token):
        raise TokenRejected("at_hash does not match the access token")
    return header, claims


# The app


def create_app(
    settings: Settings | None = None,
    http: httpx.Client | None = None,
    keys: SigningKeySource | None = None,
    pending: PendingLogins | None = None,
    metadata: ProviderMetadata | None = None,
) -> Flask:
    settings = settings or Settings.from_env()
    http = http or httpx.Client(timeout=10.0)
    pending = pending or PendingLogins()
    discovery = MetadataCache(http, settings.issuer, metadata)
    key_source: list[SigningKeySource] = [keys] if keys else []

    def signing_keys() -> SigningKeySource:
        if not key_source:
            key_source.append(jwt.PyJWKClient(discovery.get().jwks_uri, cache_keys=True, lifespan=300))
        return key_source[0]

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
        try:
            provider = discovery.get()
        except LoginFailed as failed:
            return page(error=str(failed)), 502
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
        return redirect(f"{provider.authorization_endpoint}?{query}", code=302)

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

        try:
            result = finish_login(code, login)
        except TokenRejected as rejected:
            return page(error=f"Signature or claims NOT valid. {rejected}"), 502
        except LoginFailed as failed:
            return page(error=str(failed)), 502
        return page(**result)

    def finish_login(code: str, login: PendingLogin) -> dict[str, Any]:
        provider = discovery.get()
        keys_now = signing_keys()

        # 3. Swap the code for tokens, proving who we are (secret) and that we started the login (verifier).
        body = call_json(
            "The token request",
            lambda: http.post(
                provider.token_endpoint,
                data={
                    "grant_type": "authorization_code",
                    "code": code,
                    "redirect_uri": settings.redirect_uri,
                    "code_verifier": login.code_verifier,
                },
                auth=(settings.client_id, settings.client_secret),
                headers={"Accept": "application/json"},
            ),
        )
        access_token = body.get("access_token")
        if not access_token:
            raise LoginFailed("The token answer has no access_token.")

        # 4. Check both tokens ourselves.
        header, claims = verify_access_token(access_token, keys_now, settings)
        id_header, id_claims = None, None
        if "openid" in settings.scope.split():
            if not body.get("id_token"):
                raise LoginFailed("openid was requested but no id_token came back.")
            id_header, id_claims = verify_id_token(
                body["id_token"], keys_now, settings, login.nonce, access_token
            )

        # 5. Ask /userinfo who this is, and make sure everyone talks about the same user.
        userinfo = call_json(
            "The /userinfo request",
            lambda: http.get(
                provider.userinfo_endpoint,
                headers={"Authorization": f"Bearer {access_token}", "Accept": "application/json"},
            ),
        )
        subjects = {claims["sub"], userinfo.get("sub")} | ({id_claims["sub"]} if id_claims else set())
        if len(subjects) != 1:
            raise LoginFailed(f"sub differs between the tokens and /userinfo: {sorted(map(str, subjects))}")

        return {
            "token_response": body,
            "header": header,
            "claims": claims,
            "id_header": id_header,
            "id_claims": id_claims,
            "userinfo": userinfo,
        }

    def call_json(what: str, send) -> dict[str, Any]:
        try:
            response = send()
        except httpx.HTTPError as error:
            raise LoginFailed(f"{what} could not reach AgentPass: {type(error).__name__}") from error
        body = response.json() if "json" in response.headers.get("content-type", "") else {}
        if response.status_code != 200:
            reason = f"{body.get('error', response.status_code)}: {body.get('error_description', '')}"
            raise LoginFailed(f"{what} failed. {reason}")
        return body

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
    {% if userinfo.email %}
      <p>Email (from /userinfo): <strong id="email">{{ userinfo.email }}</strong></p>
    {% endif %}
    <table>
      <tr><th>Algorithm / kid</th><td><code>{{ header.alg }} / {{ header.kid }}</code></td></tr>
      <tr><th>Issuer</th><td><code>{{ claims.iss }}</code></td></tr>
      <tr><th>Audience</th><td><code>{{ claims.aud }}</code></td></tr>
      <tr><th>Scopes</th><td><code>{{ claims.scope }}</code></td></tr>
      <tr><th>Expires</th><td>{{ time.strftime('%Y-%m-%d %H:%M:%S UTC', time.gmtime(claims.exp)) }}
        ({{ token_response.expires_in }} s token)</td></tr>
    </table>
    <h2>Access token claims</h2>
    <pre>{{ json.dumps(claims, indent=2, sort_keys=True) }}</pre>
    {% if id_claims %}
      <h2>ID token claims <small>(nonce checked)</small></h2>
      <pre id="id-token">{{ json.dumps(id_claims, indent=2, sort_keys=True) }}</pre>
    {% endif %}
    <h2>/userinfo</h2>
    <pre id="userinfo">{{ json.dumps(userinfo, indent=2, sort_keys=True) }}</pre>
  {% endif %}
  <p><a href="/">Log in again</a></p>
</body>
</html>
"""


if __name__ == "__main__":
    port = int(os.environ.get("PORT", "3000"))
    create_app().run(host="127.0.0.1", port=port, debug=False)
