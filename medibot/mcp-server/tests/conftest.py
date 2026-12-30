"""Test helpers: a stand-in for AgentPass (an ES256 key and its JWKS, its tool check, its /audit/events) and
tokens signed with it, so no AgentPass needs to run."""

from __future__ import annotations

import base64
import hashlib
import hmac
import json
import sys
import time
import uuid
from datetime import datetime
from pathlib import Path

import jwt
import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec
from starlette.testclient import TestClient

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import auth  # noqa: E402
from agentpass_api import ALLOWED, APPROVAL_REQUIRED, DENIED, Decision, denial_event  # noqa: E402
from auth import AgentPassTokenVerifier, KeySet  # noqa: E402
from data import CLINIC_TIME, Store  # noqa: E402
from server import create_app  # noqa: E402
from settings import Settings  # noqa: E402

ISSUER = "http://agentpass.test"
RESOURCE = "https://mcp.medibot.local"
KASUN = "7f1c2d3e-0000-4000-8000-000000000001"
NIMAL = "7f1c2d3e-0000-4000-8000-000000000002"
AGENT = "agent-medibot-x7k2"
# A fixed "now": Sunday 20 December 2026, 08:00 in Colombo. Dr. Perera works Mondays at 09:00.
NOW = datetime(2026, 12, 20, 8, 0, tzinfo=CLINIC_TIME)


class FakeAgentPass:
    """Signs tokens like AgentPass and serves its public key as a JWKS document."""

    def __init__(self) -> None:
        self.private_key = ec.generate_private_key(ec.SECP256R1())
        self.kid = "kid-" + uuid.uuid4().hex[:8]
        jwk = json.loads(jwt.algorithms.ECAlgorithm.to_jwk(self.private_key.public_key()))
        jwk.update({"kid": self.kid, "use": "sig", "alg": "ES256"})
        self.jwks = {"keys": [jwk]}
        self.downloads = 0

    def fetch(self) -> dict:
        self.downloads += 1
        return self.jwks

    def claims(self, **changes) -> dict:
        now = int(time.time())
        claims = {
            "iss": ISSUER,
            "sub": KASUN,
            "aud": RESOURCE,
            "client_id": AGENT,
            "scope": "doctors:read appointments:book",
            "jti": uuid.uuid4().hex,
            "iat": now,
            "exp": now + 900,
            "act": {"sub": AGENT},
            "cid": str(uuid.uuid4()),
        }
        for name, value in changes.items():
            if value is None:
                claims.pop(name, None)
            else:
                claims[name] = value
        return claims

    def token(self, header: dict | None = None, **changes) -> str:
        headers = {"kid": self.kid, "typ": "at+jwt"}
        headers.update(header or {})
        return jwt.encode(self.claims(**changes), self.private_key, algorithm="ES256", headers=headers)

    def unsigned(self, alg: str, secret: bytes | None = None, **changes) -> str:
        """A token with a hand-made header: alg none (no signature) or HS256 with the given secret."""
        header = {"alg": alg, "typ": "at+jwt", "kid": self.kid}
        parts = [_b64(json.dumps(header).encode()), _b64(json.dumps(self.claims(**changes)).encode())]
        signing_input = ".".join(parts).encode()
        signature = b"" if secret is None else hmac.new(secret, signing_input, hashlib.sha256).digest()
        return ".".join(parts) + "." + _b64(signature)

    def public_pem(self) -> bytes:
        return self.private_key.public_key().public_bytes(
            serialization.Encoding.PEM, serialization.PublicFormat.SubjectPublicKeyInfo
        )


def _b64(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


@pytest.fixture
def agentpass() -> FakeAgentPass:
    return FakeAgentPass()


@pytest.fixture
def settings() -> Settings:
    return Settings(resource=RESOURCE, authorization_server=ISSUER, public_url="http://localhost:8000")


@pytest.fixture
def verifier(agentpass: FakeAgentPass, settings: Settings) -> AgentPassTokenVerifier:
    return AgentPassTokenVerifier(settings, KeySet(settings.jwks_url, fetch=agentpass.fetch))


class FakeAgentPassApi:
    """Stands in for AgentPassApi. authorize_tool() decides like AgentPass: a payment needs a one-time
    approval for exactly this operation, and an approval is used up by the first yes. `answer` replaces the
    decision, `error` is raised instead, `down` makes AgentPass unreachable. Questions are kept in `asked`,
    yeses in `allowed`, and what this server reported itself in `reports`."""

    def __init__(self) -> None:
        self.reports: list[dict] = []
        self.asked: list[tuple[str, dict | None]] = []
        self.allowed: list[str] = []
        self.used: set[str] = set()
        self.answer: Decision | None = None
        self.error: Exception | None = None
        self.down = False
        self.closed = False

    async def aclose(self) -> None:
        self.closed = True

    async def authorize_tool(self, token, tool: str, operation: dict | None = None) -> Decision | None:
        self.asked.append((tool, operation))
        if self.down:
            return None
        if self.error is not None:
            raise self.error
        decision = self.answer or self._decide(token.claims, tool, operation)
        if decision.outcome == ALLOWED:
            self.allowed.append(tool)
        return decision

    def _decide(self, claims: dict, tool: str, operation: dict | None) -> Decision:
        if not claims.get("single_use"):
            return (
                Decision(APPROVAL_REQUIRED, "risky_scope") if tool == "pay" else Decision(ALLOWED, "allowed")
            )
        if claims.get("authorization_details") != ([operation] if operation else None):
            return Decision(DENIED, "approval_mismatch")
        if claims["jti"] in self.used:
            return Decision(DENIED, "approval_used")
        self.used.add(claims["jti"])
        return Decision(ALLOWED, "approved")

    async def report_denied(self, token, tool: str, reason: str, scope: str | None = None) -> None:
        self.reports.append(denial_event(token, tool, reason, scope))


def call(client, token: str | None, tool: str, arguments: dict | None = None, request_id: int = 1):
    """POST one tools/call to /mcp, with the token as a Bearer token (none when token is None)."""
    headers = {"Accept": "application/json, text/event-stream"}
    if token is not None:
        headers["Authorization"] = f"Bearer {token}"
    body = {
        "jsonrpc": "2.0",
        "id": request_id,
        "method": "tools/call",
        "params": {"name": tool, "arguments": arguments or {}},
    }
    return client.post("/mcp", json=body, headers=headers)


def result_of(response) -> dict:
    """The tool's answer: its JSON result, or {"error": text} for a refused call."""
    assert response.status_code == 200, response.text
    result = response.json()["result"]
    text = result["content"][0]["text"] if result.get("content") else ""
    if result.get("isError"):
        return {"error": text}
    structured = result.get("structuredContent")
    if structured is None:
        return json.loads(text)
    # A tool that returns a list comes back wrapped as {"result": [...]}.
    return structured["result"] if set(structured) == {"result"} else structured


@pytest.fixture
def make_token(agentpass: FakeAgentPass):
    """make_token(**claims): a token signed with the test key; a claim set to None is left out."""
    return agentpass.token


@pytest.fixture
def patched_jwks(monkeypatch, agentpass: FakeAgentPass) -> FakeAgentPass:
    """The real key download (KeySet._download) replaced by one that returns the test key, so the server's own
    verifier is used exactly as in production."""
    monkeypatch.setattr(auth.KeySet, "_download", lambda self: agentpass.jwks)
    return agentpass


@pytest.fixture
def api() -> FakeAgentPassApi:
    return FakeAgentPassApi()


@pytest.fixture
def store() -> Store:
    return Store(patient_links={KASUN: "kasun", NIMAL: "nimal"})


@pytest.fixture
def client(settings, patched_jwks, store, api):
    """The real app from create_app; only the key download, AgentPass's API and the clock are fake."""
    app = create_app(settings, store=store, now=lambda: NOW, api=api)
    with TestClient(app, base_url="http://localhost:8000") as test_client:
        yield test_client
