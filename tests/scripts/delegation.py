# /// script
# requires-python = ">=3.12"
# dependencies = [
#     "httpx>=0.28.1",
#     "pyjwt[crypto]>=2.10.1",
# ]
# ///
"""The whole delegation story in one go: a person lets an AI agent act for them (RFC 8693 Token Exchange).

1. You log in to the agent in your browser and allow it (authorization code + PKCE S256, state, nonce).
2. The agent swaps the code for your token (the subject token).
3. The agent gets its own token with client credentials (the actor token).
4. The agent exchanges both for a short token for one API: it says who you are (sub) and who acts (act).
5. The new token's signature is checked against jwks_uri, its header and claims are printed, and a checklist says
   whether the rules held.
6. A risky action (CIBA, FR-13): the agent asks you to approve one payment, you approve it on your phone at
   /approve with your passkey, and the agent polls /token until it gets a short, single-use token for that payment.
   --skip-ciba stops after step 5.
With --mcp-url (the MediBot MCP server, e.g. http://localhost:8000/mcp), step 5 is followed by real tool calls with
the delegated token: search_doctors, then book_appointment on the first free slot.
Any failed step or check exits non-zero.

    uv run tests/scripts/delegation.py --client-id agent-medibot-xxxx --login-hint kasun@example.com

The client secret comes from AGENTPASS_CLIENT_SECRET or is asked for without echo; it is never printed. Raw tokens
are printed only with --show-tokens. The redirect URL is read from stdin, so it can be piped in.
"""

from __future__ import annotations

import argparse
import base64
import getpass
import hashlib
import json
import os
import secrets
import sys
import time
from typing import Any
from urllib.parse import parse_qs, urlencode, urlparse

import httpx
import jwt

TOKEN_EXCHANGE = "urn:ietf:params:oauth:grant-type:token-exchange"
ACCESS_TOKEN_TYPE = "urn:ietf:params:oauth:token-type:access_token"
MAX_LIFETIME_SECONDS = 15 * 60
CIBA_GRANT = "urn:openid:params:grant-type:ciba"
MAX_CIBA_LIFETIME_SECONDS = 5 * 60
SLOW_DOWN_SECONDS = 5


class Failed(Exception):
    """A step that cannot go on; the message is for people."""


def main() -> int:
    args = parse_args()
    secret = os.environ.get("AGENTPASS_CLIENT_SECRET") or getpass.getpass(f"Client secret for {args.client_id}: ")
    if not secret:
        print("No client secret given.", file=sys.stderr)
        return 2
    try:
        with httpx.Client(timeout=10.0, follow_redirects=False) as http:
            return run(http, args, secret)
    except Failed as e:
        print(f"\nStopped: {e}", file=sys.stderr)
        return 1
    except httpx.HTTPError as e:
        print(f"\nCould not reach the server: {e}", file=sys.stderr)
        return 1


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Run the AgentPass delegation flow end to end.")
    parser.add_argument("--base", default="http://localhost:8080", help="the AgentPass issuer URL")
    parser.add_argument("--client-id", required=True, help="the agent's client id, e.g. agent-medibot-ab2c")
    parser.add_argument(
        "--redirect-uri", default="http://localhost:3000/callback", help="one of the agent's registered redirect URIs"
    )
    parser.add_argument(
        "--scope", default="openid doctors:read appointments:book", help="what you are asked to allow when you log in"
    )
    parser.add_argument("--resource", default="https://mcp.medibot.local", help="the API the new token is for")
    parser.add_argument(
        "--exchange-scope", default=None, help="what the agent asks for in the exchange (default: all you allowed)"
    )
    parser.add_argument("--skip-ciba", action="store_true", help="stop after the exchange (no payment approval)")
    parser.add_argument("--mcp-url", help="the MediBot MCP endpoint to call with the delegated token")
    parser.add_argument("--login-hint", help="your email, for the approval request (asked for when missing)")
    parser.add_argument("--ciba-scope", default="payments:write", help="the risky scope to ask approval for")
    parser.add_argument(
        "--binding-message", default="Pay LKR 2,500 to City Pharmacy", help="the exact words you will approve"
    )
    parser.add_argument(
        "--introspect-client-id",
        help="an API allowed to introspect (e.g. medibot-api), secret from AGENTPASS_INTROSPECT_SECRET; "
        "shows that the payment token is active once only",
    )
    parser.add_argument("--show-tokens", action="store_true", help="also print the raw tokens (careful)")
    return parser.parse_args()


def run(http: httpx.Client, args: argparse.Namespace, secret: str) -> int:
    metadata = discovery(http, args.base)
    issuer = metadata["issuer"]
    auth = (args.client_id, secret)

    step(1, "Log in to the agent and allow it")
    verifier = secrets.token_urlsafe(64)
    state = secrets.token_urlsafe(16)
    nonce = secrets.token_urlsafe(16)
    login_url = (
        metadata["authorization_endpoint"]
        + "?"
        + urlencode(
            {
                "response_type": "code",
                "client_id": args.client_id,
                "redirect_uri": args.redirect_uri,
                "scope": args.scope,
                "state": state,
                "nonce": nonce,
                "code_challenge": challenge(verifier),
                "code_challenge_method": "S256",
            }
        )
    )
    print("Open this in your browser, log in and allow the agent:\n")
    print(f"    {login_url}\n")
    print(f"You end up on {args.redirect_uri}?code=... (the page itself may not load; that is fine).")
    print("Copy the whole address from the address bar and paste it here (or just the code):", flush=True)
    code = read_code(sys.stdin.readline().strip(), state, issuer)

    step(2, "The agent swaps the code for your token (the subject token)")
    person = token(
        http,
        metadata,
        auth,
        {
            "grant_type": "authorization_code",
            "code": code,
            "redirect_uri": args.redirect_uri,
            "code_verifier": verifier,
        },
    )
    subject = person["access_token"]
    subject_claims = unverified(subject)
    print(f"    sub={subject_claims.get('sub')}  scope={person.get('scope')!r}  expires_in={person.get('expires_in')}s")
    show(args, "subject token", subject)

    step(3, "The agent gets its own token (the actor token)")
    machine = token(http, metadata, auth, {"grant_type": "client_credentials"})
    actor = machine["access_token"]
    print(f"    sub={unverified(actor).get('sub')}  scope={machine.get('scope')!r}")
    show(args, "actor token", actor)

    step(4, "The agent exchanges both for a token for one API")
    form = {
        "grant_type": TOKEN_EXCHANGE,
        "subject_token": subject,
        "subject_token_type": ACCESS_TOKEN_TYPE,
        "actor_token": actor,
        "actor_token_type": ACCESS_TOKEN_TYPE,
        "resource": args.resource,
    }
    if args.exchange_scope:
        form["scope"] = args.exchange_scope
    exchanged = token(http, metadata, auth, form)
    delegated = exchanged["access_token"]
    print(
        f"    issued_token_type={exchanged.get('issued_token_type')}  scope={exchanged.get('scope')!r}  "
        f"expires_in={exchanged.get('expires_in')}s  refresh_token={'yes' if 'refresh_token' in exchanged else 'no'}"
    )
    show(args, "delegated token", delegated)

    step(5, "Check the new token")
    header = jwt.get_unverified_header(delegated)
    claims = verify(http, metadata, delegated, issuer, args.resource)
    print("Header:")
    print(indent(json.dumps(header, indent=2)))
    print("Claims (signature checked against jwks_uri):")
    print(indent(json.dumps(claims, indent=2)))

    asked = set((args.exchange_scope or person.get("scope") or args.scope).split())
    granted = set(str(claims.get("scope", "")).split())
    lifetime = int(claims.get("exp", 0)) - int(claims.get("iat", 0))
    act = claims.get("act")
    checks = [
        ("act is there and names the agent", isinstance(act, dict) and act.get("sub") == args.client_id),
        ("sub is still you, not the agent", claims.get("sub") == subject_claims.get("sub")),
        (f"aud is the resource ({args.resource})", audience(claims) == [args.resource]),
        (f"scopes are only what was asked ({' '.join(sorted(granted)) or 'none'})", bool(granted) and granted <= asked),
        (f"lifetime is at most 15 minutes ({lifetime}s)", 0 < lifetime <= MAX_LIFETIME_SECONDS),
        ("still valid now", int(claims.get("exp", 0)) > time.time()),
        ("it names the consent (cid)", bool(claims.get("cid"))),
        ("no refresh token came with it", "refresh_token" not in exchanged),
        ("typ is at+jwt", str(header.get("typ", "")).lower() == "at+jwt"),
    ]
    failed = report(checks)
    if args.mcp_url:
        failed += use_tools(http, args.mcp_url, delegated, granted)
    if args.skip_ciba:
        return finish(failed)
    return finish(failed + ciba(http, metadata, auth, args, issuer, subject_claims.get("sub")))


def ciba(
    http: httpx.Client,
    metadata: dict[str, Any],
    auth: tuple[str, str],
    args: argparse.Namespace,
    issuer: str,
    person: str | None,
) -> int:
    """Steps 6 to 8: one risky action, approved by the person on their phone. Returns the number of failed checks."""
    step(6, "The agent asks you to approve one payment (CIBA)")
    endpoint = metadata.get("backchannel_authentication_endpoint")
    if not endpoint or CIBA_GRANT not in metadata.get("grant_types_supported", []):
        raise Failed("this server does not offer CIBA")
    login_hint = args.login_hint
    if not login_hint:
        print("Your email, so AgentPass knows whom to ask:", flush=True)
        login_hint = sys.stdin.readline().strip()
    if not login_hint:
        raise Failed("no email for the approval request")
    form = {
        "login_hint": login_hint,
        "scope": args.ciba_scope,
        "binding_message": args.binding_message,
        "resource": args.resource,
    }
    response = http.post(endpoint, data=form, auth=auth)
    asked = body_of(response)
    if response.status_code != 200 or "auth_req_id" not in asked:
        raise Failed(f"the approval request was refused: {oauth_error(response, asked)}")
    ticket = asked["auth_req_id"]
    interval = int(asked.get("interval", 5))
    deadline = time.monotonic() + int(asked.get("expires_in", 120))
    print(f"    {args.binding_message!r} ({args.ciba_scope})")
    print(f"\nApprove on your phone now: {issuer}/approve  ({asked.get('expires_in')} seconds)\n", flush=True)

    step(7, "The agent waits for your answer (polling /token)")
    while True:
        time.sleep(interval)
        if time.monotonic() > deadline + interval:
            raise Failed("the approval request ended without an answer")
        response = http.post(
            metadata["token_endpoint"], data={"grant_type": CIBA_GRANT, "auth_req_id": ticket}, auth=auth
        )
        answer = body_of(response)
        if response.status_code == 200 and "access_token" in answer:
            break
        error = answer.get("error")
        if error == "authorization_pending":
            print(f"    not yet ({max(0, int(deadline - time.monotonic()))} s left)", flush=True)
        elif error == "slow_down":
            interval += SLOW_DOWN_SECONDS
            print(f"    slow down: now every {interval} s", flush=True)
        elif error == "access_denied":
            raise Failed("you denied the payment (or the permission ended)")
        elif error == "expired_token":
            raise Failed("the approval request expired")
        else:
            raise Failed(f"polling failed: {oauth_error(response, answer)}")

    payment = answer["access_token"]
    print(f"    approved: scope={answer.get('scope')!r}  expires_in={answer.get('expires_in')}s")
    show(args, "payment token", payment)

    step(8, "Check the payment token")
    header = jwt.get_unverified_header(payment)
    claims = verify(http, metadata, payment, issuer, args.resource)
    print("Claims (signature checked against jwks_uri):")
    print(indent(json.dumps(claims, indent=2)))
    lifetime = int(claims.get("exp", 0)) - int(claims.get("iat", 0))
    act = claims.get("act")
    checks = [
        ("act names the agent", isinstance(act, dict) and act.get("sub") == args.client_id),
        ("sub is you", person is not None and claims.get("sub") == person),
        (f"aud is the resource ({args.resource})", audience(claims) == [args.resource]),
        (f"scope is exactly what you approved ({args.ciba_scope})", claims.get("scope") == args.ciba_scope),
        ("single_use is true", claims.get("single_use") is True),
        (f"lifetime is at most 5 minutes ({lifetime}s)", 0 < lifetime <= MAX_CIBA_LIFETIME_SECONDS),
        ("no refresh token came with it", "refresh_token" not in answer),
        ("typ is at+jwt", str(header.get("typ", "")).lower() == "at+jwt"),
    ]
    if args.introspect_client_id:
        checks += introspect_twice(http, metadata, args.introspect_client_id, payment)
    return report(checks)


def introspect_twice(
    http: httpx.Client, metadata: dict[str, Any], client_id: str, token_value: str
) -> list[tuple[str, bool]]:
    """The API's view: the payment token is active the first time it asks, and never again."""
    secret = os.environ.get("AGENTPASS_INTROSPECT_SECRET") or getpass.getpass(f"Client secret for {client_id}: ")
    endpoint = metadata.get("introspection_endpoint")
    if not endpoint:
        raise Failed("discovery has no introspection_endpoint")
    answers = []
    for _ in range(2):
        response = http.post(endpoint, data={"token": token_value}, auth=(client_id, secret))
        if response.status_code != 200:
            raise Failed(f"introspection was refused: {oauth_error(response, body_of(response))}")
        answers.append(body_of(response).get("active"))
    print(f"    introspection: first active={answers[0]}, second active={answers[1]}")
    return [
        ("the first introspection says active", answers[0] is True),
        ("every later introspection says inactive (one payment only)", answers[1] is False),
    ]


def use_tools(http: httpx.Client, url: str, token_value: str, scopes: set[str]) -> int:
    """The delegated token at work: the MCP server checks it and runs the tools for you."""
    step(5, "The agent uses the MediBot tools with the delegated token")
    found = tool_call(http, url, token_value, "search_doctors", {"date": next_weekday(0)})
    if "error" in found:
        print(f"    search_doctors refused: {found['error']}")
        return 1
    doctors = found.get("result", found)
    free = [(d["id"], slot) for d in doctors for slot in d.get("free_slots", [])]
    print(f"    search_doctors: {len(doctors)} doctors, {len(free)} free slots on {next_weekday(0)}")
    if "appointments:book" not in scopes:
        print("    (no appointments:book in the token, so no booking is tried)")
        return 0
    if not free:
        print("    no free slot to book")
        return 1
    doctor_id, slot = free[0]
    booked = tool_call(
        http, url, token_value, "book_appointment", {"doctor_id": doctor_id, "date_time": f"{next_weekday(0)}T{slot}"}
    )
    if "error" in booked:
        print(f"    book_appointment refused: {booked['error']}")
        return 1
    print(
        f"    booked {booked['doctor']} at {booked['starts_at']}: patient={booked['patient']}, "
        f"booked_by={booked['booked_by']}"
    )
    return 0


def tool_call(http: httpx.Client, url: str, token_value: str, tool: str, arguments: dict) -> dict:
    """One MCP tools/call over Streamable HTTP; {"error": ...} when it is refused."""
    response = http.post(
        url,
        json={"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": tool, "arguments": arguments}},
        headers={"Authorization": f"Bearer {token_value}", "Accept": "application/json, text/event-stream"},
    )
    if response.status_code in (401, 403):
        return {"error": f"HTTP {response.status_code} {response.headers.get('www-authenticate', '')}"}
    if response.status_code != 200:
        return {"error": f"HTTP {response.status_code}"}
    result = body_of(response).get("result", {})
    text = result.get("content", [{}])[0].get("text", "") if result.get("content") else ""
    if result.get("isError"):
        return {"error": text}
    structured = result.get("structuredContent")
    return structured if structured is not None else json.loads(text or "{}")


def next_weekday(weekday: int) -> str:
    """The next date (YYYY-MM-DD, not today) that falls on this weekday (0 = Monday)."""
    today = time.localtime()
    days = (weekday - today.tm_wday) % 7 or 7
    return time.strftime("%Y-%m-%d", time.localtime(time.time() + days * 86400))


def report(checks: list[tuple[str, bool]]) -> int:
    print("Checklist:")
    for label, passed in checks:
        print(f"    [{'ok' if passed else 'FAIL'}] {label}")
    return sum(1 for _, passed in checks if not passed)


def finish(failed: int) -> int:
    print("\nAll checks passed." if not failed else f"\n{failed} check(s) failed.")
    return 0 if not failed else 1


def body_of(response: httpx.Response) -> dict[str, Any]:
    try:
        body = response.json()
    except ValueError:
        return {}
    return body if isinstance(body, dict) else {}


def oauth_error(response: httpx.Response, body: dict[str, Any]) -> str:
    error = body.get("error", f"HTTP {response.status_code}")
    description = body.get("error_description")
    return f"{error}" + (f" ({description})" if description else "")


def discovery(http: httpx.Client, base: str) -> dict[str, Any]:
    url = base.rstrip("/") + "/.well-known/openid-configuration"
    response = http.get(url)
    if response.status_code != 200:
        raise Failed(f"discovery at {url} answered {response.status_code}")
    metadata = response.json()
    for name in ("issuer", "authorization_endpoint", "token_endpoint", "jwks_uri"):
        if not metadata.get(name):
            raise Failed(f"discovery has no {name}")
    if TOKEN_EXCHANGE not in metadata.get("grant_types_supported", []):
        raise Failed("this server does not offer Token Exchange")
    return metadata


def read_code(pasted: str, state: str, issuer: str) -> str:
    if not pasted:
        raise Failed("nothing was pasted")
    if not pasted.startswith(("http://", "https://")):
        print("    (only a code was pasted, so state and iss cannot be checked)")
        return pasted
    query = {name: values[0] for name, values in parse_qs(urlparse(pasted).query).items()}
    if "error" in query:
        raise Failed(f"the login ended with {query['error']}: {query.get('error_description', '')}".rstrip(": "))
    if query.get("state") != state:
        raise Failed("state does not match: this redirect is not from the login started here")
    if query.get("iss") != issuer:
        raise Failed(f"iss is {query.get('iss')!r}, not {issuer!r} (RFC 9207: a mix-up?)")
    if not query.get("code"):
        raise Failed("the redirect has no code")
    print("    state and iss match")
    return query["code"]


def token(http: httpx.Client, metadata: dict[str, Any], auth: tuple[str, str], form: dict[str, str]) -> dict:
    response = http.post(metadata["token_endpoint"], data=form, auth=auth)
    try:
        body = response.json()
    except ValueError:
        body = {}
    if response.status_code != 200:
        error = body.get("error", f"HTTP {response.status_code}")
        description = body.get("error_description")
        raise Failed(f"{form['grant_type']} was refused: {error}" + (f" ({description})" if description else ""))
    if "access_token" not in body:
        raise Failed(f"{form['grant_type']} gave no access_token")
    return body


def verify(http: httpx.Client, metadata: dict[str, Any], token_value: str, issuer: str, resource: str) -> dict:
    response = http.get(metadata["jwks_uri"])
    if response.status_code != 200:
        raise Failed(f"jwks_uri answered {response.status_code}")
    kid = jwt.get_unverified_header(token_value).get("kid")
    keys = [key for key in jwt.PyJWKSet.from_dict(response.json()).keys if key.key_id == kid]
    if not keys:
        raise Failed(f"no key {kid!r} in jwks_uri")
    try:
        return jwt.decode(
            token_value,
            keys[0],
            algorithms=["ES256"],
            issuer=issuer,
            audience=resource,
            options={"require": ["exp", "iat", "sub"]},
        )
    except jwt.PyJWTError as e:
        raise Failed(f"the delegated token does not check out: {e}") from e


def unverified(token_value: str) -> dict[str, Any]:
    """Only for printing who a token is for; the one that matters is verified in step 5."""
    return jwt.decode(token_value, options={"verify_signature": False})


def audience(claims: dict[str, Any]) -> list[str]:
    aud = claims.get("aud")
    return aud if isinstance(aud, list) else [aud]


def challenge(verifier: str) -> str:
    digest = hashlib.sha256(verifier.encode("ascii")).digest()
    return base64.urlsafe_b64encode(digest).rstrip(b"=").decode("ascii")


def step(number: int, title: str) -> None:
    print(f"\n{number}. {title}")


def show(args: argparse.Namespace, label: str, value: str) -> None:
    if args.show_tokens:
        print(f"    {label}: {value}")


def indent(text: str) -> str:
    return "\n".join("    " + line for line in text.splitlines())


if __name__ == "__main__":
    sys.exit(main())
