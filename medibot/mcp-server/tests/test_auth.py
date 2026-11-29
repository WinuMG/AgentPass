"""The token check: only a genuine, current AgentPass access token for this server gets through."""

from __future__ import annotations

import time

import anyio
import jwt
import pytest
from conftest import AGENT, KASUN, FakeAgentPass

from auth import AgentPassTokenVerifier, KeySet, person_and_actor


def verify(verifier: AgentPassTokenVerifier, token: str):
    return anyio.run(verifier.verify_token, token)


def test_a_genuine_token_for_this_server_is_accepted(verifier, agentpass):
    access = verify(verifier, agentpass.token())

    assert access is not None
    assert access.subject == KASUN
    assert access.client_id == AGENT
    assert access.scopes == ["doctors:read", "appointments:book"]
    assert access.resource == "https://mcp.medibot.local"
    assert access.claims["act"] == {"sub": AGENT}
    assert person_and_actor(access) == (KASUN, AGENT)


def test_a_token_for_another_api_is_refused(verifier, agentpass):
    assert verify(verifier, agentpass.token(aud="https://records.example.test")) is None
    assert verify(verifier, agentpass.token(aud=["https://records.example.test", "x"])) is None


def test_a_token_from_another_issuer_is_refused(verifier, agentpass):
    assert verify(verifier, agentpass.token(iss="https://evil.example")) is None


def test_an_expired_token_is_refused(verifier, agentpass):
    now = int(time.time())
    assert verify(verifier, agentpass.token(iat=now - 2000, exp=now - 60)) is None


def test_alg_none_and_hs256_with_the_public_key_are_refused(verifier, agentpass):
    assert verify(verifier, agentpass.unsigned("none")) is None
    assert verify(verifier, agentpass.unsigned("HS256", secret=agentpass.public_pem())) is None


def test_an_id_token_is_not_an_access_token(verifier, agentpass):
    assert verify(verifier, agentpass.token(header={"typ": "JWT"})) is None


def test_a_token_signed_by_someone_else_is_refused(verifier, agentpass):
    stranger = FakeAgentPass()
    stranger.kid = agentpass.kid  # pretends to be AgentPass's key
    assert verify(verifier, stranger.token()) is None


@pytest.mark.parametrize("claim", ["sub", "scope", "client_id", "jti", "exp", "aud", "iss"])
def test_every_claim_the_tools_rely_on_is_required(verifier, agentpass, claim):
    assert verify(verifier, agentpass.token(**{claim: None})) is None


def test_malformed_claims_are_refused(verifier, agentpass):
    assert verify(verifier, agentpass.token(scope=["doctors:read"])) is None
    assert verify(verifier, agentpass.token(act={"name": AGENT})) is None
    assert verify(verifier, "x" * 9000) is None
    assert verify(verifier, "not-a-jwt") is None


def test_a_programs_own_token_has_no_person(verifier, agentpass):
    access = verify(verifier, agentpass.token(sub=AGENT, act=None))

    assert person_and_actor(access) == (None, None)


def test_unknown_key_ids_download_the_keys_at_most_once_a_minute(agentpass, settings):
    keys = KeySet(settings.jwks_url, fetch=agentpass.fetch)
    verifier = AgentPassTokenVerifier(settings, keys)
    assert verify(verifier, agentpass.token()) is not None
    assert agentpass.downloads == 1

    for i in range(5):
        assert verify(verifier, agentpass.token(header={"kid": f"random-{i}"})) is None

    assert agentpass.downloads == 1


def test_agentpass_being_down_refuses_tokens_instead_of_letting_them_in(settings, agentpass):
    def down() -> dict:
        raise jwt.PyJWKClientConnectionError("down")

    verifier = AgentPassTokenVerifier(settings, KeySet(settings.jwks_url, fetch=down))
    assert verify(verifier, agentpass.token()) is None
