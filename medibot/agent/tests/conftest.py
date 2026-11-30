"""A fake AgentPass for the tests: real ES256-signed tokens and AgentPass's answers, over httpx.MockTransport.

No AgentPass, MCP server or Anthropic key is needed. `FakeAgentPass` records every request, and its `answers`
can be changed by a test (e.g. `fake.exchange_errors = ["invalid_grant"]`).
"""

from __future__ import annotations

import base64
import hashlib
import json
import time
import uuid
from typing import Any
from urllib.parse import parse_qs

import httpx
import jwt
import pytest
from cryptography.hazmat.primitives.asymmetric import ec

from settings import Settings

ISSUER = "http://localhost:8090"
CLIENT_ID = "agent-medibot-ab2c"
CLIENT_SECRET = "s3cret/with:odd+chars"
RESOURCE = "https://mcp.medibot.local"
KASUN_SUB = "6f1c2a7e-0000-4000-8000-000000000001"
KASUN_EMAIL = "kasun@example.com"
KID = "test-key"

PRIVATE_KEY = ec.generate_private_key(ec.SECP256R1())
PUBLIC_JWK = json.loads(jwt.algorithms.ECAlgorithm.to_jwk(PRIVATE_KEY.public_key()))
PUBLIC_JWK.update({"kid": KID, "use": "sig", "alg": "ES256"})


@pytest.fixture
def anyio_backend() -> str:
    return "asyncio"


def make_settings(**overrides: Any) -> Settings:
    values = {
        "issuer": ISSUER,
        "client_id": CLIENT_ID,
        "client_secret": CLIENT_SECRET,
        "redirect_uri": "http://localhost:3001/callback",
        "resource": RESOURCE,
        "mcp_url": "http://localhost:8000/mcp",
        "anthropic_api_key": "test-key",
    }
    values.update(overrides)
    return Settings(**values)


def sign(claims: dict[str, Any], typ: str = "at+jwt", key: Any = None, kid: str = KID) -> str:
    return jwt.encode(claims, key or PRIVATE_KEY, algorithm="ES256", headers={"typ": typ, "kid": kid})


def at_hash(token: str) -> str:
    digest = hashlib.sha256(token.encode()).digest()
    return base64.urlsafe_b64encode(digest[:16]).rstrip(b"=").decode()


def access_token(**overrides: Any) -> str:
    now = int(time.time())
    claims = {
        "iss": ISSUER,
        "sub": KASUN_SUB,
        "aud": CLIENT_ID,
        "client_id": CLIENT_ID,
        "scope": "openid email doctors:read appointments:book medicine:order records:read",
        "iat": now,
        "exp": now + 900,
        "jti": uuid.uuid4().hex,
        "cid": "consent-1",
    }
    claims.update(overrides)
    return sign({k: v for k, v in claims.items() if v is not None})


def id_token(nonce: str, access: str, **overrides: Any) -> str:
    now = int(time.time())
    claims = {
        "iss": ISSUER,
        "sub": KASUN_SUB,
        "aud": CLIENT_ID,
        "iat": now,
        "exp": now + 900,
        "nonce": nonce,
        "at_hash": at_hash(access),
        "email": KASUN_EMAIL,
        "email_verified": True,
    }
    claims.update(overrides)
    return sign({k: v for k, v in claims.items() if v is not None}, typ="JWT")


class FakeAgentPass:
    """AgentPass's endpoints, with switches for the failures a test wants."""

    def __init__(self) -> None:
        self.requests: list[tuple[str, dict[str, str], dict[str, str]]] = []
        self.nonce = ""
        self.login_access: str | None = None
        self.login_id_token: str | None = None
        self.exchange_errors: list[str] = []
        self.exchange_expires_in = 900
        self.exchange_count = 0
        self.agent_token_count = 0
        self.bc_error: str | None = None
        self.ciba_answers: list[str | dict] = []
        self.issuer_in_discovery = ISSUER

    @property
    def transport(self) -> httpx.MockTransport:
        return httpx.MockTransport(self.handle)

    def forms(self, path: str) -> list[dict[str, str]]:
        return [form for p, form, _ in self.requests if p == path]

    def handle(self, request: httpx.Request) -> httpx.Response:
        path = request.url.path
        form = {k: v[0] for k, v in parse_qs(request.content.decode()).items()} if request.content else {}
        self.requests.append((path, form, dict(request.headers)))
        if path == "/.well-known/openid-configuration":
            return httpx.Response(200, json=self.discovery())
        if path == "/jwks.json":
            return httpx.Response(200, json={"keys": [PUBLIC_JWK]})
        if request.headers.get("authorization") != _basic(CLIENT_ID, CLIENT_SECRET):
            return _error(401, "invalid_client")
        if path == "/token":
            return self.token(form)
        if path == "/bc-authorize":
            if self.bc_error:
                return _error(400, self.bc_error, "Too many approval requests are waiting for this user")
            return httpx.Response(200, json={"auth_req_id": "ticket-1", "expires_in": 120, "interval": 5})
        return httpx.Response(404)

    def discovery(self) -> dict:
        return {
            "issuer": self.issuer_in_discovery,
            "authorization_endpoint": f"{ISSUER}/authorize",
            "token_endpoint": f"{ISSUER}/token",
            "jwks_uri": f"{ISSUER}/jwks.json",
            "backchannel_authentication_endpoint": f"{ISSUER}/bc-authorize",
            "code_challenge_methods_supported": ["S256"],
            "grant_types_supported": [
                "authorization_code",
                "client_credentials",
                "urn:ietf:params:oauth:grant-type:token-exchange",
                "urn:openid:params:grant-type:ciba",
            ],
        }

    def token(self, form: dict[str, str]) -> httpx.Response:
        grant = form.get("grant_type")
        if grant == "authorization_code":
            access = self.login_access or access_token()
            return httpx.Response(
                200,
                json={
                    "access_token": access,
                    "id_token": self.login_id_token or id_token(self.nonce, access),
                    "token_type": "Bearer",
                    "expires_in": 900,
                },
            )
        if grant == "client_credentials":
            self.agent_token_count += 1
            token = access_token(sub=CLIENT_ID, scope="doctors:read")
            return httpx.Response(200, json={"access_token": token, "expires_in": 900, "token_type": "Bearer"})
        if grant == "urn:ietf:params:oauth:grant-type:token-exchange":
            self.exchange_count += 1
            if self.exchange_errors:
                return _error(400, self.exchange_errors.pop(0))
            token = access_token(aud=RESOURCE, scope=form["scope"], act={"sub": CLIENT_ID})
            return httpx.Response(
                200,
                json={
                    "access_token": token,
                    "issued_token_type": "urn:ietf:params:oauth:token-type:access_token",
                    "expires_in": self.exchange_expires_in,
                    "token_type": "Bearer",
                    "scope": form["scope"],
                },
            )
        if grant == "urn:openid:params:grant-type:ciba":
            answer = self.ciba_answers.pop(0) if self.ciba_answers else "authorization_pending"
            if isinstance(answer, dict):
                return httpx.Response(200, json=answer)
            return _error(400, answer)
        return _error(400, "unsupported_grant_type")


def payment_answer(scope: str = "payments:write") -> dict:
    token = access_token(aud=RESOURCE, scope=scope, act={"sub": CLIENT_ID}, single_use=True)
    return {"access_token": token, "token_type": "Bearer", "expires_in": 300, "scope": scope}


def _basic(user: str, password: str) -> str:
    from urllib.parse import quote

    raw = f"{quote(user, safe='')}:{quote(password, safe='')}".encode()
    return "Basic " + base64.b64encode(raw).decode()


def _error(status: int, error: str, description: str = "") -> httpx.Response:
    return httpx.Response(status, json={"error": error, "error_description": description})


@pytest.fixture
def fake() -> FakeAgentPass:
    return FakeAgentPass()


@pytest.fixture
def settings() -> Settings:
    return make_settings()
