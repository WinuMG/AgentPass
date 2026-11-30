"""The login's checks: discovery, the ID token and the access token, PKCE helpers, settings."""

from __future__ import annotations

import base64
import hashlib
import time

import httpx
import jwt
import pytest
from conftest import (
    CLIENT_ID,
    ISSUER,
    KASUN_EMAIL,
    KASUN_SUB,
    access_token,
    id_token,
    make_settings,
    sign,
)
from cryptography.hazmat.primitives.asymmetric import ec

from oauth import AgentPass, AgentPassError, PendingLogin, PendingLogins, TokenRejected, basic_auth, make_pkce

pytestmark = pytest.mark.anyio


def agentpass_for(fake, settings) -> AgentPass:
    return AgentPass(settings, httpx.AsyncClient(transport=fake.transport))


def pending(nonce: str = "the-nonce") -> PendingLogin:
    return PendingLogin("verifier", nonce, time.monotonic())


async def test_a_good_login_gives_who_logged_in(fake, settings):
    fake.nonce = "the-nonce"
    login = await agentpass_for(fake, settings).finish_login("code-1", pending())
    assert (login.sub, login.email) == (KASUN_SUB, KASUN_EMAIL)
    assert login.expires_at > time.time()
    form = fake.forms("/token")[0]
    assert form == {
        "grant_type": "authorization_code",
        "code": "code-1",
        "redirect_uri": settings.redirect_uri,
        "code_verifier": "verifier",
    }


async def test_a_replayed_id_token_with_another_nonce_is_refused(fake, settings):
    fake.nonce = "someone-elses-nonce"
    with pytest.raises(TokenRejected, match="nonce"):
        await agentpass_for(fake, settings).finish_login("code-1", pending())


async def test_an_id_token_for_another_app_is_refused(fake, settings):
    access = access_token()
    fake.login_access = access
    fake.login_id_token = id_token("the-nonce", access, aud="another-app")
    with pytest.raises(TokenRejected):
        await agentpass_for(fake, settings).finish_login("code-1", pending())


async def test_an_id_token_for_another_access_token_is_refused(fake, settings):
    fake.login_id_token = id_token("the-nonce", access_token())
    with pytest.raises(TokenRejected, match="at_hash"):
        await agentpass_for(fake, settings).finish_login("code-1", pending())


async def test_an_id_token_used_as_access_token_is_refused(fake, settings):
    claims = jwt.decode(access_token(), options={"verify_signature": False})
    fake.login_access = sign(claims, typ="JWT")
    fake.nonce = "the-nonce"
    with pytest.raises(TokenRejected, match="typ"):
        await agentpass_for(fake, settings).finish_login("code-1", pending())


async def test_a_token_signed_by_another_key_is_refused(fake, settings):
    access = sign(
        jwt.decode(access_token(), options={"verify_signature": False}), key=ec.generate_private_key(ec.SECP256R1())
    )
    fake.login_access = access
    fake.login_id_token = id_token("the-nonce", access)
    with pytest.raises(TokenRejected):
        await agentpass_for(fake, settings).finish_login("code-1", pending())


async def test_an_hs256_token_is_refused(fake, settings):
    claims = jwt.decode(access_token(), options={"verify_signature": False})
    access = jwt.encode(claims, "x" * 32, algorithm="HS256", headers={"typ": "at+jwt", "kid": "test-key"})
    fake.login_access = access
    fake.login_id_token = id_token("the-nonce", access)
    with pytest.raises(TokenRejected):
        await agentpass_for(fake, settings).finish_login("code-1", pending())


async def test_an_already_delegated_token_is_not_a_login(fake, settings):
    access = access_token(act={"sub": "agent-other"})
    fake.login_access = access
    fake.login_id_token = id_token("the-nonce", access)
    with pytest.raises(TokenRejected, match="delegated"):
        await agentpass_for(fake, settings).finish_login("code-1", pending())


async def test_a_login_without_email_is_refused(fake, settings):
    access = access_token()
    fake.login_access = access
    fake.login_id_token = id_token("the-nonce", access, email=None)
    with pytest.raises(TokenRejected, match="email"):
        await agentpass_for(fake, settings).finish_login("code-1", pending())


async def test_a_token_from_another_issuer_is_refused(fake, settings):
    access = access_token(iss="http://evil.example")
    fake.login_access = access
    fake.login_id_token = id_token("the-nonce", access)
    with pytest.raises(TokenRejected):
        await agentpass_for(fake, settings).finish_login("code-1", pending())


async def test_discovery_for_another_issuer_is_refused(fake, settings):
    fake.issuer_in_discovery = "http://evil.example"
    with pytest.raises(AgentPassError, match="issuer"):
        await agentpass_for(fake, settings).metadata()


async def test_a_refused_code_gives_the_oauth_error(fake, settings):
    agentpass = AgentPass(make_settings(client_secret="wrong"), httpx.AsyncClient(transport=fake.transport))
    with pytest.raises(AgentPassError) as refused:
        await agentpass.finish_login("code-1", pending())
    assert refused.value.error == "invalid_client"


async def test_the_login_url_asks_for_pkce_and_no_resource(fake, settings):
    url = await agentpass_for(fake, settings).authorization_url("st", "no", "ch")
    query = httpx.URL(url).params
    assert url.startswith(f"{ISSUER}/authorize?")
    assert query["client_id"] == CLIENT_ID
    assert query["code_challenge_method"] == "S256"
    assert query["code_challenge"] == "ch"
    assert "resource" not in query  # AgentPass refuses resource at /authorize for agents
    assert "payments:write" not in query["scope"].split()


def test_pkce_challenge_is_s256_of_the_verifier():
    verifier, challenge = make_pkce()
    digest = hashlib.sha256(verifier.encode()).digest()
    assert challenge == base64.urlsafe_b64encode(digest).rstrip(b"=").decode()
    assert 43 <= len(verifier) <= 128


def test_basic_auth_form_encodes_both_parts():
    header = basic_auth("agent-x", "a:b/c+d")
    assert base64.b64decode(header.removeprefix("Basic ")).decode() == "agent-x:a%3Ab%2Fc%2Bd"


def test_a_pending_login_can_be_taken_once():
    logins = PendingLogins()
    logins.put("state", pending())
    assert logins.take("state") is not None
    assert logins.take("state") is None


def test_a_pending_login_expires():
    logins = PendingLogins(ttl_seconds=0)
    logins.put("state", pending())
    assert logins.take("state") is None


@pytest.mark.parametrize(
    ("overrides", "problem"),
    [
        ({"client_secret": ""}, "required"),
        ({"issuer": "http://agentpass.example.com"}, "https"),
        ({"mcp_url": "http://tools.example.com/mcp"}, "https"),
        ({"login_scope": "openid email payments:write"}, "payments:write"),
        ({"redirect_uri": "javascript:alert(1)"}, "http"),
    ],
)
def test_unsafe_settings_are_refused(overrides, problem):
    with pytest.raises(ValueError, match=problem):
        make_settings(**overrides)


def test_settings_never_print_secrets():
    text = repr(make_settings())
    assert "s3cret" not in text and "test-key" not in text
