"""Test helpers: a stand-in for AgentPass (an ES256 key and its JWKS) and tokens signed with it."""

from __future__ import annotations

import base64
import hashlib
import hmac
import json
import sys
import time
import uuid
from pathlib import Path

import jwt
import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from auth import AgentPassTokenVerifier, KeySet  # noqa: E402
from settings import Settings  # noqa: E402

ISSUER = "http://agentpass.test"
RESOURCE = "https://mcp.medibot.local"
KASUN = "7f1c2d3e-0000-4000-8000-000000000001"
AGENT = "agent-medibot-x7k2"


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
