"""Prints a token for tests/k6/tool-authorization.js: MediBot acting for Kasun, allowed to search doctors.

    uv run python tests/k6/agent_token.py

Needs scripts/seed_demo.py first. It also switches off the limit of the demo agent, so the test measures the check and
not the limit. For a test system only.
"""

from __future__ import annotations

import sys
from pathlib import Path

import httpx

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))

from agentpass_demo import (  # noqa: E402
    ACCESS_TOKEN_TYPE,
    MEDIBOT_REDIRECT,
    RESOURCE,
    TOKEN_EXCHANGE,
    Browser,
    DemoError,
    SeedState,
    authorize_agent,
    problem,
    token,
)


def no_limit(seed: SeedState) -> None:
    with Browser(seed.issuer) as admin:
        admin.login(seed.admin, seed.admin_totp_secret)
        address = f"/admin/api/agents/{seed.agent_id}"
        limit = admin.admin_get(address)["limit"]
        if limit["enabled"]:
            wanted = {"enabled": False, "perMinute": limit["perMinute"], "version": limit["version"]}
            changed = admin.put(f"{address}/limit", wanted)
            if changed.status_code != 200:
                raise DemoError(f"the limit could not be switched off: {problem(changed)}")


def agent_token(seed: SeedState) -> str:
    medibot = (seed.agent_client_id, seed.agent_client_secret)
    with Browser(seed.issuer) as kasun, httpx.Client(timeout=15.0) as http:
        kasun.login(seed.kasun)
        code, verifier, _ = authorize_agent(kasun, seed.agent_client_id, "openid doctors:read")
        form = {"grant_type": "authorization_code", "code": code, "redirect_uri": MEDIBOT_REDIRECT}
        login = token(http, seed.issuer, medibot, form | {"code_verifier": verifier})["access_token"]
        actor = token(http, seed.issuer, medibot, {"grant_type": "client_credentials"})["access_token"]
        exchange = {
            "grant_type": TOKEN_EXCHANGE,
            "subject_token": login,
            "subject_token_type": ACCESS_TOKEN_TYPE,
            "actor_token": actor,
            "actor_token_type": ACCESS_TOKEN_TYPE,
            "resource": RESOURCE,
            "scope": "doctors:read",
        }
        return str(token(http, seed.issuer, medibot, exchange)["access_token"])


if __name__ == "__main__":
    state = SeedState.load()
    no_limit(state)
    print(agent_token(state))
