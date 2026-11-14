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
    at_hash,
    create_app,
    make_pkce,
    verify_access_token,
    verify_id_token,
)

SETTINGS = Settings()
USER_ID = "6d1d5d71-4edb-430b-876e-8d86b4ef6baa"
ISSUER = SETTINGS.issuer


class FakeKeys:
    """Stands in for PyJWKClient: one known public key."""

    def __init__(self, public_key):
        self.public_key = public_key

    def get_signing_key_from_jwt(self, token):
        return type("SigningKey", (), {"key": self.public_key})()


@pytest.fixture
def signing_key():
    return ec.generate_private_key(ec.SECP256R1())


def sign(private_key, claims, typ):
    return jwt.encode(claims, private_key, algorithm="ES256", headers={"kid": "kid-1", "typ": typ})


def access_token(private_key, **claims):
    now = int(time.time())
    body = {
        "iss": ISSUER,
        "sub": USER_ID,
        "aud": SETTINGS.client_id,
        "client_id": SETTINGS.client_id,
        "scope": "openid profile email",
        "iat": now,
        "exp": now + 900,
        "jti": "jti-1",
    }
    body.update(claims)
    return sign(private_key, body, "at+jwt")


def id_token(private_key, nonce, for_access_token, typ="JWT", **claims):
    now = int(time.time())
    body = {
        "iss": ISSUER,
        "sub": USER_ID,
        "aud": SETTINGS.client_id,
        "iat": now,
        "exp": now + 900,
        "auth_time": now,
        "nonce": nonce,
        "at_hash": at_hash(for_access_token),
        "email": "kasun@example.com",
        "email_verified": False,
    }
    body.update(claims)
    return sign(private_key, body, typ)


DISCOVERY = {
    "issuer": ISSUER,
    "authorization_endpoint": f"{ISSUER}/authorize",
    "token_endpoint": f"{ISSUER}/oauth2/token",  # not the default path: proves the app uses discovery
    "userinfo_endpoint": f"{ISSUER}/me",
    "jwks_uri": f"{ISSUER}/jwks.json",
    "code_challenge_methods_supported": ["S256"],
}


class FakeAgentPass:
    """A fake AgentPass (discovery, /token, /userinfo) that records what the app sent.

    By default /token answers with a valid access token and an ID token carrying the nonce the app sent to
    /authorize. Tests change `discovery`, `token_answer` or `userinfo_answer` to break one thing at a time.
    """

    def __init__(self, private_key):
        self.private_key = private_key
        self.discovery = dict(DISCOVERY)
        self.nonce = None
        self.token_answer = None
        self.userinfo_answer = None
        self.requests: list[httpx.Request] = []

    def __call__(self, request: httpx.Request) -> httpx.Response:
        self.requests.append(request)
        path = request.url.path
        if path == "/.well-known/openid-configuration":
            return httpx.Response(200, json=self.discovery)
        if path == "/oauth2/token":
            if self.token_answer is not None:
                return self.token_answer(self) if callable(self.token_answer) else self.token_answer
            token = access_token(self.private_key)
            return httpx.Response(200, json=self.tokens(token, id_token(self.private_key, self.nonce, token)))
        if path == "/me":
            if self.userinfo_answer is not None:
                return self.userinfo_answer
            return httpx.Response(
                200, json={"sub": USER_ID, "email": "kasun@example.com", "email_verified": False}
            )
        return httpx.Response(404)

    @staticmethod
    def tokens(access, identity=None):
        body = {"access_token": access, "token_type": "Bearer", "expires_in": 900, "scope": "openid email"}
        if identity is not None:
            body["id_token"] = identity
        return body

    def sent(self, path):
        return [r for r in self.requests if r.url.path == path]


@pytest.fixture
def agentpass(signing_key):
    return FakeAgentPass(signing_key)


def make_client(signing_key, agentpass, pending=None, settings=SETTINGS):
    app = create_app(
        settings,
        http=httpx.Client(transport=httpx.MockTransport(agentpass)),
        keys=FakeKeys(signing_key.public_key()),
        pending=pending,
    )
    app.config["TESTING"] = True
    return app.test_client()


def start(client, agentpass) -> dict[str, str]:
    """GET / and return the /authorize query parameters; the fake remembers the nonce."""
    response = client.get("/")
    assert response.status_code == 302
    location = urlparse(response.headers["Location"])
    assert f"{location.scheme}://{location.netloc}{location.path}" == DISCOVERY["authorization_endpoint"]
    params = {name: values[0] for name, values in parse_qs(location.query).items()}
    agentpass.nonce = params["nonce"]
    return params


def finish(client, params, **extra):
    return client.get("/callback", query_string={"code": "the-code", "state": params["state"], **extra})


# PKCE and the start of the login


def test_pkce_verifier_and_challenge():
    verifier, challenge = make_pkce()

    assert re.fullmatch(r"[A-Za-z0-9_-]{43,128}", verifier)
    expected = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    assert challenge == expected
    assert make_pkce()[0] != verifier


def test_start_uses_the_discovered_authorize_url_with_full_pkce(signing_key, agentpass):
    params = start(make_client(signing_key, agentpass), agentpass)

    assert params["response_type"] == "code"
    assert params["client_id"] == "test-app"
    assert params["redirect_uri"] == "http://localhost:3000/callback"
    assert params["code_challenge_method"] == "S256"
    assert len(params["state"]) >= 43 and len(params["nonce"]) >= 43
    assert "code_verifier" not in params


def test_discovery_is_read_once_and_cached(signing_key, agentpass):
    client = make_client(signing_key, agentpass)
    params = start(client, agentpass)
    finish(client, params)
    start(client, agentpass)

    assert len(agentpass.sent("/.well-known/openid-configuration")) == 1


def test_a_discovery_document_for_another_issuer_is_refused(signing_key, agentpass):
    agentpass.discovery["issuer"] = "https://evil.example"

    response = make_client(signing_key, agentpass).get("/")

    assert response.status_code == 502
    assert "not the configured" in response.get_data(as_text=True)


def test_a_server_without_s256_is_refused(signing_key, agentpass):
    agentpass.discovery["code_challenge_methods_supported"] = ["plain"]

    assert make_client(signing_key, agentpass).get("/").status_code == 502


# The full login


def test_successful_login_shows_tokens_and_userinfo(signing_key, agentpass):
    client = make_client(signing_key, agentpass)
    params = start(client, agentpass)

    response = finish(client, params)

    html = response.get_data(as_text=True)
    assert response.status_code == 200
    assert "Signature valid" in html
    assert USER_ID in html
    assert "kasun@example.com" in html
    assert "nonce checked" in html
    # The verifier sent to the discovered token endpoint matches the published challenge.
    sent = parse_qs(agentpass.sent("/oauth2/token")[0].content.decode())
    verifier = sent["code_verifier"][0]
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    assert challenge == params["code_challenge"]
    assert sent["redirect_uri"] == ["http://localhost:3000/callback"]
    assert agentpass.sent("/oauth2/token")[0].headers["Authorization"].startswith("Basic ")
    # /userinfo got the access token as a bearer token, never in the URL.
    userinfo_request = agentpass.sent("/me")[0]
    assert userinfo_request.headers["Authorization"].startswith("Bearer ")
    assert "access_token" not in str(userinfo_request.url)


# State checks


def test_wrong_state_is_refused_before_calling_token(signing_key, agentpass):
    client = make_client(signing_key, agentpass)
    start(client, agentpass)

    response = client.get("/callback", query_string={"code": "the-code", "state": "attacker-state"})

    assert response.status_code == 400
    assert "State mismatch" in response.get_data(as_text=True)
    assert agentpass.sent("/oauth2/token") == []


def test_callback_without_a_started_login_is_refused(signing_key, agentpass):
    response = make_client(signing_key, agentpass).get("/callback", query_string={"code": "c", "state": "s"})

    assert response.status_code == 400
    assert agentpass.sent("/oauth2/token") == []


def test_a_callback_works_only_once(signing_key, agentpass):
    client = make_client(signing_key, agentpass)
    params = start(client, agentpass)
    finish(client, params)

    assert finish(client, params).status_code == 400
    assert len(agentpass.sent("/oauth2/token")) == 1


def test_expired_login_is_refused(signing_key, agentpass):
    client = make_client(signing_key, agentpass, PendingLogins(ttl_seconds=0))
    params = start(client, agentpass)

    response = finish(client, params)

    assert response.status_code == 400
    assert "expired" in response.get_data(as_text=True)
    assert agentpass.sent("/oauth2/token") == []


def test_deny_shows_the_agentpass_error_escaped(signing_key, agentpass):
    client = make_client(signing_key, agentpass)
    params = start(client, agentpass)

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
    assert agentpass.sent("/oauth2/token") == []


def test_token_endpoint_error_is_shown(signing_key, agentpass):
    agentpass.token_answer = httpx.Response(400, json={"error": "invalid_grant", "error_description": "used"})
    client = make_client(signing_key, agentpass)

    response = finish(client, start(client, agentpass))

    assert response.status_code == 502
    assert "invalid_grant" in response.get_data(as_text=True)


# Access token checks


@pytest.mark.parametrize(
    ("claims", "reason"),
    [
        ({"aud": "other-app"}, "InvalidAudienceError"),
        ({"iss": "https://evil.example"}, "InvalidIssuerError"),
        ({"exp": int(time.time()) - 60}, "ExpiredSignatureError"),
    ],
)
def test_wrong_access_token_claims_are_rejected(signing_key, agentpass, claims, reason):
    def answer(fake):
        token = access_token(signing_key, **claims)
        return httpx.Response(200, json=fake.tokens(token, id_token(signing_key, fake.nonce, token)))

    agentpass.token_answer = answer
    client = make_client(signing_key, agentpass)

    response = finish(client, start(client, agentpass))

    html = response.get_data(as_text=True)
    assert response.status_code == 502
    assert reason in html and "Signature valid" not in html


def test_access_token_signed_by_another_key_is_rejected(signing_key, agentpass):
    other_key = ec.generate_private_key(ec.SECP256R1())

    def answer(fake):
        token = access_token(other_key)
        return httpx.Response(200, json=fake.tokens(token, id_token(signing_key, fake.nonce, token)))

    agentpass.token_answer = answer
    client = make_client(signing_key, agentpass)

    response = finish(client, start(client, agentpass))

    assert response.status_code == 502
    assert "InvalidSignatureError" in response.get_data(as_text=True)


def test_changed_payload_is_rejected(signing_key):
    header, payload, signature = access_token(signing_key).split(".")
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


def test_an_id_token_is_not_an_access_token(signing_key):
    token = access_token(signing_key)
    # Has every claim an access token needs, so only the type can stop it.
    disguised = id_token(signing_key, "n", token, jti="jti-9", client_id=SETTINGS.client_id, scope="openid")

    with pytest.raises(TokenRejected, match="Expected typ 'at\\+jwt'"):
        verify_access_token(disguised, FakeKeys(signing_key.public_key()), SETTINGS)


# ID token checks


def test_a_wrong_nonce_is_rejected(signing_key, agentpass):
    def answer(fake):
        token = access_token(signing_key)
        return httpx.Response(
            200, json=fake.tokens(token, id_token(signing_key, "nonce-of-an-old-login", token))
        )

    agentpass.token_answer = answer
    client = make_client(signing_key, agentpass)

    response = finish(client, start(client, agentpass))

    html = response.get_data(as_text=True)
    assert response.status_code == 502
    assert "nonce" in html and "Signature valid" not in html
    assert agentpass.sent("/me") == []


def test_a_missing_nonce_is_rejected(signing_key):
    token = access_token(signing_key)

    with pytest.raises(TokenRejected, match="nonce"):
        verify_id_token(
            id_token(signing_key, None, token),
            FakeKeys(signing_key.public_key()),
            SETTINGS,
            "expected",
            token,
        )


def test_an_access_token_is_not_an_id_token(signing_key):
    token = access_token(signing_key)

    with pytest.raises(TokenRejected, match="Expected typ 'JWT'"):
        verify_id_token(token, FakeKeys(signing_key.public_key()), SETTINGS, "n", token)


def test_an_id_token_for_another_access_token_is_rejected(signing_key):
    token = access_token(signing_key)
    other = access_token(signing_key, jti="jti-2")

    with pytest.raises(TokenRejected, match="at_hash"):
        verify_id_token(
            id_token(signing_key, "n", other), FakeKeys(signing_key.public_key()), SETTINGS, "n", token
        )


def test_an_id_token_for_another_app_is_rejected(signing_key):
    token = access_token(signing_key)

    with pytest.raises(TokenRejected, match="InvalidAudienceError"):
        verify_id_token(
            id_token(signing_key, "n", token, aud="other-app"),
            FakeKeys(signing_key.public_key()),
            SETTINGS,
            "n",
            token,
        )


def test_openid_without_an_id_token_is_refused(signing_key, agentpass):
    agentpass.token_answer = lambda fake: httpx.Response(200, json=fake.tokens(access_token(signing_key)))
    client = make_client(signing_key, agentpass)

    response = finish(client, start(client, agentpass))

    assert response.status_code == 502
    assert "no id_token" in response.get_data(as_text=True)


# /userinfo


def test_a_different_sub_in_userinfo_is_rejected(signing_key, agentpass):
    agentpass.userinfo_answer = httpx.Response(200, json={"sub": "someone-else"})
    client = make_client(signing_key, agentpass)

    response = finish(client, start(client, agentpass))

    html = response.get_data(as_text=True)
    assert response.status_code == 502
    assert "sub differs" in html and "Signature valid" not in html


def test_a_userinfo_error_is_shown(signing_key, agentpass):
    agentpass.userinfo_answer = httpx.Response(
        401, json={"error": "invalid_token", "error_description": "bad"}
    )
    client = make_client(signing_key, agentpass)

    response = finish(client, start(client, agentpass))

    assert response.status_code == 502
    assert "invalid_token" in response.get_data(as_text=True)


def test_pending_logins_are_taken_once():
    pending = PendingLogins()
    pending.put("s", PendingLogin("v", "n", time.monotonic()))

    assert pending.take("s") is not None
    assert pending.take("s") is None
