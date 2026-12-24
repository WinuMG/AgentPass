"""Browser journeys: a real Chrome on the real, running AgentPass and console. Nothing here is faked but the finger on
the passkey (Chrome's own virtual authenticator) and the two client apps' callback pages.

Before `uv run --group browser pytest tests/browser` (from the repo root), on an empty database:
1. AgentPass and the console with the dev profile, and the tool server (steps 1 to 3 in deploy/docker-compose.demo.yml).
   Not the e2e profile: these tests approve payments with a passkey, as a person does.
2. AGENTPASS_CONSOLE and MEDIBOT_MCP_URL when they are not http://localhost:5173/console and http://localhost:8000/mcp.

Screenshots of every page in three sizes go to tests/browser/screenshots (git-ignored).
"""

from __future__ import annotations

import os
from collections.abc import Callable, Iterator
from pathlib import Path

import pytest
from playwright.sync_api import Browser, BrowserContext, Page, Route, sync_playwright

from agentpass_demo import DemoError, SeedState

CLIENT_APPS = ("http://localhost:3000/**", "http://localhost:3001/callback**")


@pytest.fixture(scope="session")
def seed() -> SeedState:
    try:
        return SeedState.load()
    except DemoError as error:
        pytest.fail(str(error), pytrace=False)


@pytest.fixture(scope="session")
def console_url() -> str:
    return os.environ.get("AGENTPASS_CONSOLE", "http://localhost:5173/console").rstrip("/")


@pytest.fixture(scope="session")
def mcp_url() -> str:
    return os.environ.get("MEDIBOT_MCP_URL", "http://localhost:8000/mcp")


@pytest.fixture(scope="session")
def screenshots() -> Path:
    folder = Path(__file__).parent / "screenshots"
    folder.mkdir(exist_ok=True)
    return folder


@pytest.fixture(scope="session")
def chrome() -> Iterator[Browser]:
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(channel="chrome", headless=True)
        yield browser
        browser.close()


@pytest.fixture(scope="session")
def new_person(chrome: Browser) -> Iterator[Callable[[], Page]]:
    """Opens a browser of its own for one person, with a passkey-capable "device". A page error or a script the
    page's own policy blocks fails the test that is running."""
    contexts: list[BrowserContext] = []

    def open_browser() -> Page:
        context = chrome.new_context(viewport={"width": 1280, "height": 900})
        contexts.append(context)
        context.set_default_timeout(10_000)
        page = context.new_page()
        page.problems = []  # type: ignore[attr-defined]
        page.on("pageerror", lambda error: page.problems.append(str(error)))  # type: ignore[attr-defined]
        page.on(
            "console",
            lambda message: (
                page.problems.append(message.text)  # type: ignore[attr-defined]
                if "Content Security Policy" in message.text
                else None
            ),
        )
        devices = context.new_cdp_session(page)
        devices.send("WebAuthn.enable")
        device = devices.send(
            "WebAuthn.addVirtualAuthenticator",
            {
                "options": {
                    "protocol": "ctap2",
                    "transport": "internal",
                    "hasResidentKey": True,
                    "hasUserVerification": True,
                    "isUserVerified": True,
                    # Nobody touches the sensor yet: the login page offers passkeys by itself, and a finger that is
                    # always there would log in before the test has typed a password.
                    "automaticPresenceSimulation": False,
                }
            },
        )

        def finger(touching: bool) -> None:
            devices.send(
                "WebAuthn.setAutomaticPresenceSimulation",
                {"authenticatorId": device["authenticatorId"], "enabled": touching},
            )

        page.finger = finger  # type: ignore[attr-defined]
        for app in CLIENT_APPS:
            context.route(app, client_app)
        return page

    yield open_browser
    for context in contexts:
        context.close()


def client_app(route: Route) -> None:
    """The client app's page after the login; the test reads the code from the address, as the app would."""
    route.fulfill(status=200, content_type="text/html", body="<title>Client app</title>Back in the app")
