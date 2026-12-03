"""Day 44: the web app. Login checks, the session cookie, CSRF, and the chat stream."""

from __future__ import annotations

import json

import httpx
import pytest
from conftest import ISSUER, KASUN_EMAIL, access_token
from langchain_core.language_models.fake_chat_models import GenericFakeChatModel
from langchain_core.messages import AIMessage

from tokens import LoginRequired
from web import COOKIE, LOGIN_STARTS_PER_MINUTE, create_app

pytestmark = pytest.mark.anyio
ORIGIN = "http://localhost:3001"


class FakeModel(GenericFakeChatModel):
    def bind_tools(self, tools, **kwargs):
        return self


@pytest.fixture
def app(fake, settings):
    model = FakeModel(messages=iter([AIMessage("Dr. Perera is a cardiologist."), AIMessage("Second answer.")]))
    app = create_app(settings, http=httpx.AsyncClient(transport=fake.transport), model=model)

    async def no_tools(session):
        return []

    app.state.bot.tools.tools = no_tools
    return app


@pytest.fixture
async def browser(app):
    async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url=ORIGIN) as client:
        yield client


async def log_in(browser, fake) -> httpx.Response:
    start = await browser.get("/login")
    query = httpx.URL(start.headers["location"]).params
    fake.nonce = query["nonce"]
    return await browser.get("/callback", params={"code": "code-1", "state": query["state"], "iss": ISSUER})


async def csrf_of(browser) -> str:
    return (await browser.get("/api/me")).json()["csrf"]


async def test_not_logged_in_goes_to_login(browser):
    response = await browser.get("/")
    assert response.status_code == 303 and response.headers["location"] == "/login"


async def test_login_redirects_to_agentpass_with_pkce_and_sets_a_safe_cookie(browser):
    response = await browser.get("/login")
    location = httpx.URL(response.headers["location"])
    assert str(location).startswith(f"{ISSUER}/authorize")
    assert location.params["code_challenge_method"] == "S256"
    assert location.params["state"] and location.params["nonce"]
    cookie = response.headers["set-cookie"].lower()
    assert "httponly" in cookie and "samesite=lax" in cookie


@pytest.mark.parametrize("path", ["/", "/login"])
async def test_a_page_opened_under_another_host_name_moves_to_the_configured_one(app, path):
    # Uvicorn prints http://127.0.0.1:3001, but AgentPass sends the login back to http://localhost:3001/callback. A
    # cookie belongs to one host name, so a login started on 127.0.0.1 would come back to no session (and every chat
    # POST would fail the Origin check): the page first moves to the redirect URI's host name.
    async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://127.0.0.1:3001") as other:
        response = await other.get(path)
    assert response.status_code == 303
    assert response.headers["location"] == f"{ORIGIN}{path}"
    assert "set-cookie" not in response.headers


async def test_too_many_login_starts_from_one_address_are_slowed_down(app):
    # Each /login makes a session and a pending login; a loop from one address must not flood the app.
    async with httpx.AsyncClient(
        transport=httpx.ASGITransport(app=app, client=("203.0.113.7", 50000)), base_url=ORIGIN
    ) as flooder:
        answers = [(await flooder.get("/login")).status_code for _ in range(LOGIN_STARTS_PER_MINUTE + 1)]
    async with httpx.AsyncClient(
        transport=httpx.ASGITransport(app=app, client=("203.0.113.8", 50000)), base_url=ORIGIN
    ) as someone_else:
        other = await someone_else.get("/login")

    assert answers[:-1] == [303] * LOGIN_STARTS_PER_MINUTE
    assert answers[-1] == 429
    assert other.status_code == 303


async def test_a_full_login_shows_the_chat_with_a_new_session_id(browser, fake):
    before = (await browser.get("/login")).cookies[COOKIE]
    query = httpx.URL((await browser.get("/login")).headers["location"]).params
    fake.nonce = query["nonce"]
    done = await browser.get("/callback", params={"code": "c", "state": query["state"], "iss": ISSUER})
    assert done.status_code == 303 and done.headers["location"] == "/"
    assert done.cookies[COOKIE] != before  # no session fixation
    assert (await browser.get("/")).status_code == 200
    me = (await browser.get("/api/me")).json()
    assert me["email"] == KASUN_EMAIL and me["csrf"]


async def test_no_page_ever_shows_a_token(browser, fake):
    fake.login_access = access_token()
    await log_in(browser, fake)
    for path in ("/", "/api/me"):
        assert fake.login_access not in (await browser.get(path)).text


async def test_a_callback_with_another_state_is_refused(browser, fake):
    await browser.get("/login")
    response = await browser.get("/callback", params={"code": "c", "state": "forged", "iss": ISSUER})
    assert response.status_code == 400
    assert fake.forms("/token") == []


async def test_a_callback_without_a_login_started_here_is_refused(browser, fake):
    response = await browser.get("/callback", params={"code": "c", "state": "x", "iss": ISSUER})
    assert response.status_code == 400


async def test_a_callback_from_another_issuer_is_refused(browser, fake):
    query = httpx.URL((await browser.get("/login")).headers["location"]).params
    response = await browser.get("/callback", params={"code": "c", "state": query["state"], "iss": "http://evil"})
    assert response.status_code == 400
    assert fake.forms("/token") == []


async def test_a_callback_cannot_be_used_twice(browser, fake):
    query = httpx.URL((await browser.get("/login")).headers["location"]).params
    fake.nonce = query["nonce"]
    params = {"code": "c", "state": query["state"], "iss": ISSUER}
    assert (await browser.get("/callback", params=params)).status_code == 303
    assert (await browser.get("/callback", params=params)).status_code == 400


async def test_denying_on_the_consent_page_is_explained(browser):
    query = httpx.URL((await browser.get("/login")).headers["location"]).params
    response = await browser.get("/callback", params={"error": "access_denied", "state": query["state"], "iss": ISSUER})
    assert response.status_code == 403 and "did not allow" in response.text


async def test_an_error_page_shows_text_not_html(browser):
    query = httpx.URL((await browser.get("/login")).headers["location"]).params
    params = {"error": "<script>alert(1)</script>", "state": query["state"], "iss": ISSUER}
    response = await browser.get("/callback", params=params)
    assert "<script>" not in response.text and "&lt;script&gt;" in response.text


async def test_pages_have_security_headers(browser):
    response = await browser.get("/login")
    assert "script-src 'self'" in response.headers["content-security-policy"]
    assert response.headers["x-frame-options"] == "DENY"
    assert response.headers["referrer-policy"] == "no-referrer"


async def test_chat_streams_the_answer(browser, fake):
    await log_in(browser, fake)
    response = await browser.post(
        "/chat",
        json={"message": "Find a cardiologist"},
        headers={"X-CSRF-Token": await csrf_of(browser), "Origin": ORIGIN},
    )
    assert response.status_code == 200
    events = [json.loads(line) for line in response.text.splitlines()]
    assert events == [{"type": "answer", "text": "Dr. Perera is a cardiologist."}]


async def test_chat_without_the_csrf_token_is_refused(browser, fake):
    await log_in(browser, fake)
    response = await browser.post("/chat", json={"message": "hi"}, headers={"Origin": ORIGIN})
    assert response.status_code == 403


async def test_chat_from_another_site_is_refused(browser, fake):
    await log_in(browser, fake)
    headers = {"X-CSRF-Token": await csrf_of(browser), "Origin": "http://evil.example"}
    response = await browser.post("/chat", json={"message": "hi"}, headers=headers)
    assert response.status_code == 403


async def test_chat_needs_a_login(browser):
    response = await browser.post("/chat", json={"message": "hi"}, headers={"Origin": ORIGIN})
    assert response.status_code == 401


@pytest.mark.parametrize("body", [{"message": ""}, {"message": "x" * 2001}, {"text": "hi"}, ["hi"]])
async def test_a_bad_message_is_refused(browser, fake, body):
    await log_in(browser, fake)
    headers = {"X-CSRF-Token": await csrf_of(browser), "Origin": ORIGIN}
    assert (await browser.post("/chat", json=body, headers=headers)).status_code == 400


async def test_one_chat_at_a_time_per_session(app, browser, fake):
    await log_in(browser, fake)
    session = app.state.bot.sessions.get(browser.cookies[COOKIE])
    headers = {"X-CSRF-Token": await csrf_of(browser), "Origin": ORIGIN}
    async with session.busy:
        response = await browser.post("/chat", json={"message": "hi"}, headers=headers)
    assert response.status_code == 429


async def test_an_ended_consent_asks_the_page_to_log_in_again(app, browser, fake):
    await log_in(browser, fake)

    async def consent_over(session):
        raise LoginRequired()

    app.state.bot.tools.tools = consent_over
    headers = {"X-CSRF-Token": await csrf_of(browser), "Origin": ORIGIN}
    response = await browser.post("/chat", json={"message": "hi"}, headers=headers)
    assert [json.loads(line) for line in response.text.splitlines()] == [{"type": "login_required"}]


async def test_an_unexpected_failure_shows_a_plain_message(app, browser, fake):
    await log_in(browser, fake)

    async def broken(session):
        raise RuntimeError("secret detail")

    app.state.bot.tools.tools = broken
    headers = {"X-CSRF-Token": await csrf_of(browser), "Origin": ORIGIN}
    response = await browser.post("/chat", json={"message": "hi"}, headers=headers)
    assert "secret detail" not in response.text
    assert json.loads(response.text.splitlines()[0])["type"] == "error"


async def test_logout_needs_the_csrf_token_and_ends_the_session(browser, fake):
    await log_in(browser, fake)
    assert (await browser.post("/logout", headers={"Origin": ORIGIN})).status_code == 403
    csrf = await csrf_of(browser)
    assert (await browser.post("/logout", headers={"X-CSRF-Token": csrf, "Origin": ORIGIN})).status_code == 200
    assert (await browser.get("/api/me")).status_code == 401
