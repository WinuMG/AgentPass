import base64
import hashlib
import json
import re
import time
from urllib.parse import parse_qs, urlparse

import httpx
import jwt
import pytest
from cryptography.hazmat.primitives.asymmetric import ec

from app import (
    PendingLogin,
    PendingLogins,
    Settings,
    TokenRejected,
    create_app,
    make_pkce,
    verify_access_token,
)

SETTINGS = Settings()
USER_ID = "6d1d5d71-4edb-430b-876e-8d86b4ef6baa"


class FakeKeys:
    """Stands in for PyJWKClient: one known public key."""

    def __init__(self, public_key):
        self.public_key = public_key

    def get_signing_key_from_jwt(self, token):
        return type("SigningKey", (), {"key": self.public_key})()


@pytest.fixture
def signing_key():
    return ec.generate_private_key(ec.SECP256R1())


def make_token(private_key, **overrides):
    now = int(time.time())
    claims = {
        "iss": SETTINGS.issuer,
        "sub": USER_ID,
        "aud": SETTINGS.client_id,
        "client_id": SETTINGS.client_id,
        "scope": "openid profile email",
        "iat": now,
        "exp": now + 900,
        "jti": "jti-1",
    }
    claims.update(overrides.pop("claims", {}))
    headers = {"kid": "kid-1", "typ": overrides.pop("typ", "at+jwt")}
    return jwt.encode(claims, private_key, algorithm=overrides.pop("alg", "ES256"), headers=headers)


class FakeTokenEndpoint:
    """A fake AgentPass /token that records what the app sent."""

    def __init__(self, response: httpx.Response | None = None, token: str | None = None):
        self.response = response
        self.token = token
        self.requests: list[httpx.Request] = []

    def __call__(self, request: httpx.Request) -> httpx.Response:
        self.requests.append(request)
        if self.response is not None:
            return self.response
        body = {"access_token": self.token, "token_type": "Bearer", "expires_in": 900, "scope": "openid"}
        return httpx.Response(200, json=body)


def make_client(signing_key, endpoint: FakeTokenEndpoint, pending: PendingLogins | None = None):
    app = create_app(
        SETTINGS,
        http=httpx.Client(transport=httpx.MockTransport(endpoint)),
        keys=FakeKeys(signing_key.public_key()),
        pending=pending,
    )
    app.config["TESTING"] = True
    return app.test_client()


def start(client) -> dict[str, str]:
    """GET / and return the /authorize query parameters."""
    response = client.get("/")
    assert response.status_code == 302
    location = urlparse(response.headers["Location"])
    assert f"{location.scheme}://{location.netloc}{location.path}" == "http://localhost:8080/authorize"
    return {name: values[0] for name, values in parse_qs(location.query).items()}


def test_pkce_verifier_and_challenge():
    verifier, challenge = make_pkce()

    assert re.fullmatch(r"[A-Za-z0-9_-]{43,128}", verifier)
    expected = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    assert challenge == expected
    assert make_pkce()[0] != verifier


def test_start_sends_a_full_pkce_request(signing_key):
    client = make_client(signing_key, FakeTokenEndpoint())

    params = start(client)

    assert params["response_type"] == "code"
    assert params["client_id"] == "test-app"
    assert params["redirect_uri"] == "http://localhost:3000/callback"
    assert params["code_challenge_method"] == "S256"
    assert len(params["state"]) >= 43 and len(params["nonce"]) >= 43
    assert "code_verifier" not in params


def test_successful_login_shows_user_id_and_valid_signature(signing_key):
    endpoint = FakeTokenEndpoint(token=make_token(signing_key))
    client = make_client(signing_key, endpoint)
    params = start(client)

    response = client.get("/callback", query_string={"code": "the-code", "state": params["state"]})

    assert response.status_code == 200
    html = response.get_data(as_text=True)
    assert "Signature valid" in html
    assert USER_ID in html
    # The app proved it started this login: the verifier it sent matches the challenge it published.
    sent = parse_qs(endpoint.requests[0].content.decode())
    verifier = sent["code_verifier"][0]
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    assert challenge == params["code_challenge"]
    assert sent["code"] == ["the-code"]
    assert sent["redirect_uri"] == ["http://localhost:3000/callback"]
    assert endpoint.requests[0].headers["Authorization"].startswith("Basic ")


def test_wrong_state_is_refused_before_calling_token(signing_key):
    endpoint = FakeTokenEndpoint(token=make_token(signing_key))
    client = make_client(signing_key, endpoint)
    start(client)

    response = client.get("/callback", query_string={"code": "the-code", "state": "attacker-state"})

    assert response.status_code == 400
    assert "State mismatch" in response.get_data(as_text=True)
    assert endpoint.requests == []


def test_callback_without_a_started_login_is_refused(signing_key):
    endpoint = FakeTokenEndpoint(token=make_token(signing_key))
    client = make_client(signing_key, endpoint)

    response = client.get("/callback", query_string={"code": "c", "state": "s"})

    assert response.status_code == 400
    assert endpoint.requests == []


def test_a_callback_works_only_once(signing_key):
    endpoint = FakeTokenEndpoint(token=make_token(signing_key))
    client = make_client(signing_key, endpoint)
    params = start(client)
    client.get("/callback", query_string={"code": "c", "state": params["state"]})

    response = client.get("/callback", query_string={"code": "c", "state": params["state"]})

    assert response.status_code == 400
    assert len(endpoint.requests) == 1


def test_expired_login_is_refused(signing_key):
    pending = PendingLogins(ttl_seconds=0)
    endpoint = FakeTokenEndpoint(token=make_token(signing_key))
    client = make_client(signing_key, endpoint, pending)
    params = start(client)

    response = client.get("/callback", query_string={"code": "c", "state": params["state"]})

    assert response.status_code == 400
    assert "expired" in response.get_data(as_text=True)
    assert endpoint.requests == []


def test_deny_shows_the_agentpass_error_escaped(signing_key):
    endpoint = FakeTokenEndpoint()
    client = make_client(signing_key, endpoint)
    params = start(client)

    response = client.get(
        "/callback",
        query_string={
            "error": "access_denied",
            "error_description": "<script>x</script>",
            "state": params["state"],
        },
    )

    html = response.get_data(as_text=True)
    assert response.status_code == 400
    assert "access_denied" in html
    assert "<script>x</script>" not in html and "&lt;script&gt;" in html
    assert endpoint.requests == []


def test_token_endpoint_error_is_shown(signing_key):
    error = httpx.Response(400, json={"error": "invalid_grant", "error_description": "used"})
    client = make_client(signing_key, FakeTokenEndpoint(response=error))
    params = start(client)

    response = client.get("/callback", query_string={"code": "c", "state": params["state"]})

    assert response.status_code == 502
    assert "invalid_grant" in response.get_data(as_text=True)


@pytest.mark.parametrize(
    ("claims", "reason"),
    [
        ({"aud": "other-app"}, "InvalidAudienceError"),
        ({"iss": "https://evil.example"}, "InvalidIssuerError"),
        ({"exp": int(time.time()) - 60}, "ExpiredSignatureError"),
    ],
)
def test_wrong_claims_are_rejected(signing_key, claims, reason):
    client = make_client(signing_key, FakeTokenEndpoint(token=make_token(signing_key, claims=claims)))
    params = start(client)

    response = client.get("/callback", query_string={"code": "c", "state": params["state"]})

    html = response.get_data(as_text=True)
    assert response.status_code == 502
    assert reason in html and "Signature valid" not in html


def test_token_signed_by_another_key_is_rejected(signing_key):
    other_key = ec.generate_private_key(ec.SECP256R1())
    client = make_client(signing_key, FakeTokenEndpoint(token=make_token(other_key)))
    params = start(client)

    response = client.get("/callback", query_string={"code": "c", "state": params["state"]})

    assert response.status_code == 502
    assert "InvalidSignatureError" in response.get_data(as_text=True)


def test_changed_payload_is_rejected(signing_key):
    header, payload, signature = make_token(signing_key).split(".")
    claims = json.loads(base64.urlsafe_b64decode(payload + "=="))
    claims["scope"] = "payments:write"
    forged_payload = base64.urlsafe_b64encode(json.dumps(claims).encode()).rstrip(b"=").decode()

    with pytest.raises(TokenRejected, match="InvalidSignatureError"):
        verify_access_token(
            f"{header}.{forged_payload}.{signature}", FakeKeys(signing_key.public_key()), SETTINGS
        )


def test_alg_none_is_rejected(signing_key):
    unsigned = jwt.encode({"sub": USER_ID}, None, algorithm="none", headers={"typ": "at+jwt"})

    with pytest.raises(TokenRejected, match="InvalidAlgorithmError"):
        verify_access_token(unsigned, FakeKeys(signing_key.public_key()), SETTINGS)


def test_a_non_access_token_is_rejected(signing_key):
    id_token_like = make_token(signing_key, typ="JWT")

    with pytest.raises(TokenRejected, match="Not an access token"):
        verify_access_token(id_token_like, FakeKeys(signing_key.public_key()), SETTINGS)


def test_pending_logins_are_taken_once():
    pending = PendingLogins()
    pending.put("s", PendingLogin("v", "n", time.monotonic()))

    assert pending.take("s") is not None
    assert pending.take("s") is None
