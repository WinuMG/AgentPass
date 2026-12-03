"""The end-to-end test runs against real, running services; nothing here is faked.

Before `uv run pytest tests/e2e` (from the repo root):
1. AgentPass with the dev and e2e profiles (e2e lets an approval skip the passkey, on this computer only):
       ./mvnw spring-boot:run "-Dspring-boot.run.profiles=dev,e2e"
2. uv run python scripts/seed_demo.py
3. The tool server with the seeded settings:
       . scripts/demo-env.ps1; cd medibot/mcp-server; uv run python server.py

AGENTPASS_ISSUER and MEDIBOT_MCP_URL point the test elsewhere (defaults: the seeded issuer, localhost:8000).
"""

from __future__ import annotations

import os
from collections.abc import Iterator

import httpx
import pytest

from agentpass_demo import DemoError, SeedState


@pytest.fixture(scope="session")
def seed() -> SeedState:
    try:
        state = SeedState.load()
    except DemoError as error:
        pytest.fail(str(error), pytrace=False)
    state.issuer = os.environ.get("AGENTPASS_ISSUER", state.issuer).rstrip("/")
    return state


@pytest.fixture(scope="session")
def mcp_url() -> str:
    return os.environ.get("MEDIBOT_MCP_URL", "http://localhost:8000/mcp")


@pytest.fixture(scope="session")
def http(seed: SeedState, mcp_url: str) -> Iterator[httpx.Client]:
    """A plain client (MediBot's own calls), after checking that everything is running."""
    with httpx.Client(timeout=20.0, follow_redirects=False) as client:
        must_answer(client, f"{seed.issuer}/.well-known/openid-configuration", "AgentPass")
        tool_server = mcp_url.removesuffix("/mcp")
        must_answer(client, f"{tool_server}/.well-known/oauth-protected-resource", "the MediBot tool server")
        yield client


def must_answer(client: httpx.Client, url: str, name: str) -> None:
    try:
        answered = client.get(url).status_code == 200
    except httpx.HTTPError:
        answered = False
    if not answered:
        pytest.fail(f"{name} is not answering at {url}: start it first (see tests/e2e/conftest.py)", pytrace=False)
