"""Day 45: MediBot's own token, and one small delegated token per scope."""

from __future__ import annotations

import time

import httpx
import jwt
import pytest
from conftest import CLIENT_ID, KASUN_EMAIL, KASUN_SUB, RESOURCE, access_token

from oauth import ACCESS_TOKEN_TYPE, TOKEN_EXCHANGE_GRANT, AgentPass, Login
from sessions import CachedToken, Session
from tokens import LoginRequired, TokenError, Tokens

pytestmark = pytest.mark.anyio


def logged_in_session(expires_in: float = 900) -> Session:
    session = Session(id="s1")
    login_token = access_token()
    session.login = Login(KASUN_SUB, KASUN_EMAIL, login_token, time.time() + expires_in)
    return session


def tokens_for(fake, settings) -> Tokens:
    return Tokens(AgentPass(settings, httpx.AsyncClient(transport=fake.transport)))


async def test_the_exchange_sends_kasuns_token_medibots_token_one_scope_and_the_resource(fake, settings):
    session = logged_in_session()
    token = await tokens_for(fake, settings).get_delegated_token(session, "doctors:read")
    form = fake.forms("/token")[-1]
    assert form["grant_type"] == TOKEN_EXCHANGE_GRANT
    assert form["subject_token"] == session.login.access_token
    assert form["subject_token_type"] == ACCESS_TOKEN_TYPE
    assert form["actor_token_type"] == ACCESS_TOKEN_TYPE
    actor = jwt.decode(form["actor_token"], options={"verify_signature": False})
    assert actor["sub"] == CLIENT_ID  # MediBot's own token
    assert form["scope"] == "doctors:read"
    assert form["resource"] == RESOURCE
    claims = jwt.decode(token, options={"verify_signature": False})
    assert claims["scope"] == "doctors:read" and claims["act"] == {"sub": CLIENT_ID}


async def test_tokens_are_kept_per_scope(fake, settings):
    tokens = tokens_for(fake, settings)
    session = logged_in_session()
    first = await tokens.get_delegated_token(session, "doctors:read")
    again = await tokens.get_delegated_token(session, "doctors:read")
    other = await tokens.get_delegated_token(session, "appointments:book")
    assert first == again != other
    assert fake.exchange_count == 2
    assert fake.agent_token_count == 1  # MediBot's own token is kept too


async def test_tokens_are_kept_per_session(fake, settings):
    tokens = tokens_for(fake, settings)
    kasun, other = logged_in_session(), logged_in_session()
    other.id = "s2"
    await tokens.get_delegated_token(kasun, "doctors:read")
    await tokens.get_delegated_token(other, "doctors:read")
    assert fake.exchange_count == 2


async def test_a_token_about_to_expire_is_replaced(fake, settings):
    tokens = tokens_for(fake, settings)
    session = logged_in_session()
    session.delegated["doctors:read"] = CachedToken("old", time.time() + 30)
    assert await tokens.get_delegated_token(session, "doctors:read") != "old"
    assert fake.exchange_count == 1


async def test_a_token_is_never_kept_past_the_login(fake, settings):
    session = logged_in_session(expires_in=120)
    await tokens_for(fake, settings).get_delegated_token(session, "doctors:read")
    assert session.delegated["doctors:read"].expires_at <= session.login.expires_at


async def test_forget_makes_the_next_call_exchange_again(fake, settings):
    tokens = tokens_for(fake, settings)
    session = logged_in_session()
    await tokens.get_delegated_token(session, "doctors:read")
    tokens.forget(session, "doctors:read")
    await tokens.get_delegated_token(session, "doctors:read")
    assert fake.exchange_count == 2


async def test_an_expired_login_needs_a_new_login(fake, settings):
    with pytest.raises(LoginRequired):
        await tokens_for(fake, settings).get_delegated_token(logged_in_session(expires_in=-1), "doctors:read")
    assert fake.exchange_count == 0


async def test_invalid_grant_once_gets_a_new_medibot_token_and_tries_again(fake, settings):
    fake.exchange_errors = ["invalid_grant"]
    tokens = tokens_for(fake, settings)
    assert await tokens.get_delegated_token(logged_in_session(), "doctors:read")
    assert fake.exchange_count == 2
    assert fake.agent_token_count == 2


async def test_invalid_grant_twice_means_the_login_or_consent_is_over(fake, settings):
    fake.exchange_errors = ["invalid_grant", "invalid_grant"]
    session = logged_in_session()
    session.delegated["records:read"] = CachedToken("still-here", time.time() + 900)
    with pytest.raises(LoginRequired):
        await tokens_for(fake, settings).get_delegated_token(session, "doctors:read")
    assert session.delegated == {}
    assert fake.exchange_count == 2


async def test_a_scope_kasun_did_not_allow_is_an_error_not_a_smaller_token(fake, settings):
    fake.exchange_errors = ["invalid_scope"]
    with pytest.raises(TokenError, match="not allowed"):
        await tokens_for(fake, settings).get_delegated_token(logged_in_session(), "records:read")
    assert fake.exchange_count == 1


async def test_unreachable_agentpass_is_a_clear_error(settings):
    def down(_: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("down")

    tokens = Tokens(AgentPass(settings, httpx.AsyncClient(transport=httpx.MockTransport(down))))
    with pytest.raises(TokenError):
        await tokens.get_delegated_token(logged_in_session(), "doctors:read")
