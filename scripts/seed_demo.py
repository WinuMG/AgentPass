"""Day 49: make the demo start the same way every time.

The audit log can never be deleted (a database trigger refuses it), so each demo starts from a fresh database:

    docker compose -f deploy/docker-compose.yml down -v
    docker compose -f deploy/docker-compose.yml up -d
    # start AgentPass with the dev profile (it registers the medibot-mcp client), then:
    uv run python scripts/seed_demo.py

What it does, through AgentPass's own APIs (so every step is checked and audited like a real one):
1. Checks AgentPass is up and knows the medibot-mcp client (only the dev profile registers it).
2. Signs up Kasun and Nimal (the patients), an admin, a developer and an auditor. An account that exists already is
   kept.
3. Makes the admin an administrator: the one step done in SQL, because no API may do it (README, "Admin console").
4. Logs the admin in with a 2-step code (turning 2-step login on the first time): the admin API needs a strong
   login.
5. Registers MediBot as an AI agent of Kasun's (or keeps the one from the last run).
6. Gives the developer and the auditor their roles, and turns on their 2-step login.
7. Adds the policy "A person approves every booking" for MediBot, switched off: the demo switches it on.
8. Writes what the other parts need, all git-ignored:
   - scripts/.demo-seed.json   accounts, passwords, 2-step secrets, MediBot's client: for tests/e2e
   - medibot/agent/.env        MediBot's client id and secret (other lines, such as the API key, are kept)
   - scripts/demo-env.ps1      the tool server's settings, PATIENT_LINKS with Kasun's and Nimal's account ids
   - deploy/.env.demo          the same, for the tool server in a container (deploy/docker-compose.demo.yml)

Doctors and medicines need no seeding: they are fixed in medibot/mcp-server/data.py and start fresh each time the
tool server starts.
"""

from __future__ import annotations

import argparse
import subprocess
import sys
from datetime import UTC, datetime, timedelta
from pathlib import Path

import httpx

from agentpass_demo import (
    MEDIBOT_REDIRECT,
    RESOURCE,
    ROOT,
    Account,
    Browser,
    DemoError,
    SeedState,
    body_of,
    problem,
)

AGENT_NAME = "MediBot"
POLICY_NAME = "A person approves every booking"
AGENT_SCOPES = [
    "openid",
    "email",
    "doctors:read",
    "appointments:book",
    "medicine:order",
    "records:read",
    "payments:write",
]
RISKY_SCOPES = ["payments:write"]
AGENT_DAYS = 30
AGENT_ENV = ROOT / "medibot" / "agent" / ".env"
MCP_ENV = ROOT / "scripts" / "demo-env.ps1"
MCP_COMPOSE_ENV = ROOT / "deploy" / ".env.demo"


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Create the demo accounts and the MediBot agent.")
    parser.add_argument("--issuer", default="http://localhost:8080", help="AgentPass's issuer URL")
    parser.add_argument("--compose-file", default="deploy/docker-compose.yml", help="for the one SQL step")
    parser.add_argument("--database", default="agentpass", help="the database AgentPass uses")
    parser.add_argument("--mcp-client-secret", default="medibot-mcp-secret", help="the dev profile's secret")
    parser.add_argument("--kasun", default="kasun@example.com")
    parser.add_argument("--nimal", default="nimal@example.com")
    parser.add_argument("--admin", default="admin@example.com")
    parser.add_argument("--developer", default="developer@example.com")
    parser.add_argument("--auditor", default="auditor@example.com")
    parser.add_argument("--password", default="demo-password-2026", help="for all demo accounts")
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    issuer = args.issuer.rstrip("/")
    try:
        state = seed(args, issuer)
    except DemoError as error:
        print(f"\nStopped: {error}", file=sys.stderr)
        return 1
    except httpx.HTTPError as error:
        print(f"\nCould not reach AgentPass at {issuer}: {error}", file=sys.stderr)
        return 1
    print_next_steps(state)
    return 0


def seed(args: argparse.Namespace, issuer: str) -> SeedState:
    old = load_previous(issuer)
    state = SeedState(
        issuer=issuer,
        kasun=Account(args.kasun, args.password),
        nimal=Account(args.nimal, args.password),
        admin=Account(args.admin, args.password),
        developer=Account(args.developer, args.password),
        auditor=Account(args.auditor, args.password),
        admin_totp_secret=old.admin_totp_secret if old else "",
        developer_totp_secret=old.developer_totp_secret if old else "",
        auditor_totp_secret=old.auditor_totp_secret if old else "",
        agent_client_secret=old.agent_client_secret if old else "",
    )

    step(1, f"AgentPass at {issuer}")
    check_server(issuer, args.mcp_client_secret)

    people = (state.kasun, state.nimal, state.admin, state.developer, state.auditor)
    step(2, "Accounts")
    with Browser(issuer) as browser:
        for account in people:
            made = browser.signup(account)
            print(f"    {account.email}: {'created' if made else 'already there'}")

    step(3, f"Make {state.admin.email} an admin (SQL)")
    make_admin(args, state.admin.email)

    step(4, "Admin login with a 2-step code")
    with Browser(issuer) as admin:
        admin.login(state.admin, state.admin_totp_secret)
        if not state.admin_totp_secret:
            state.admin_totp_secret = admin.turn_on_totp()
            print("    2-step login turned on (the secret is saved in scripts/.demo-seed.json)")
        state.save()  # the 2-step secret must never be lost: the next run logs in with it
        for account in people:
            account.user_id = admin.user_id(account.email)
            print(f"    {account.email}: {account.user_id}")

        step(5, f"The {AGENT_NAME} agent")
        register_agent(admin, state)

        step(6, "The developer and the auditor")
        give_role(admin, state.developer, "DEVELOPER")
        give_role(admin, state.auditor, "AUDITOR")

        step(7, "The policy for bookings")
        add_booking_policy(admin, state)
    state.save()
    state.developer_totp_secret = second_step(issuer, state.developer, state.developer_totp_secret)
    state.auditor_totp_secret = second_step(issuer, state.auditor, state.auditor_totp_secret)
    state.save()

    step(8, "Settings for the other parts")
    write_agent_env(state)
    write_mcp_env(state, args.mcp_client_secret)
    return state


def load_previous(issuer: str) -> SeedState | None:
    """The last run's state, when it was for this AgentPass (it holds the admin's 2-step secret)."""
    try:
        old = SeedState.load()
    except DemoError:
        return None
    return old if old.issuer == issuer else None


def check_server(issuer: str, mcp_secret: str) -> None:
    with httpx.Client(timeout=10.0) as http:
        discovery = http.get(f"{issuer}/.well-known/openid-configuration")
        if discovery.status_code != 200 or discovery.json().get("issuer") != issuer:
            raise DemoError(f"no AgentPass with issuer {issuer} (is it running? is AGENTPASS_ISSUER the same?)")
        known = http.post(f"{issuer}/introspect", data={"token": "x"}, auth=("medibot-mcp", mcp_secret))
        if known.status_code != 200:
            raise DemoError(
                "AgentPass does not know the medibot-mcp client: start it with the dev profile "
                '(./mvnw spring-boot:run "-Dspring-boot.run.profiles=dev")'
            )
    print("    up, and the medibot-mcp client is registered")


def make_admin(args: argparse.Namespace, email: str) -> None:
    # The email is passed as a psql variable (:'email' quotes it), never pasted into the SQL text.
    command = [
        "docker",
        "compose",
        "-f",
        str(ROOT / args.compose_file),
        "exec",
        "-T",
        "postgres",
        "psql",
        "-U",
        "agentpass",
        "-d",
        args.database,
        "-v",
        "ON_ERROR_STOP=1",
        "-v",
        f"email={email}",
        "-tA",
    ]
    sql = (
        "insert into user_roles (user_id, role) select id, 'ADMIN' from users where lower(email) = lower(:'email') "
        "on conflict (user_id, role) do update set role = excluded.role returning user_id;\n"
    )
    done = subprocess.run(command, input=sql, capture_output=True, text=True, check=False)
    if done.returncode != 0 or not done.stdout.strip():
        raise DemoError(f"the SQL step failed: {(done.stderr or done.stdout).strip() or 'no such account'}")
    print("    done")


def register_agent(admin: Browser, state: SeedState) -> None:
    kasun = state.kasun.user_id
    existing = [
        agent
        for agent in admin.admin_get("/admin/api/agents")
        if agent.get("name") == AGENT_NAME and str(agent.get("ownerUserId")) == kasun
    ]
    usable = [agent for agent in existing if agent.get("status") == "active"]
    if usable:
        agent = usable[0]
        state.agent_id, state.agent_client_id = str(agent["id"]), agent["clientId"]
        if not state.agent_client_secret:
            # The secret is shown only once: without the saved one, make a new one.
            rotated = admin.post(f"/admin/api/agents/{state.agent_id}/secret")
            if rotated.status_code != 200:
                raise DemoError(f"a new secret for {AGENT_NAME} failed: {problem(rotated)}")
            state.agent_client_secret = body_of(rotated)["clientSecret"]
        print(f"    kept {state.agent_client_id}")
        return
    expires = (datetime.now(UTC) + timedelta(days=AGENT_DAYS)).isoformat(timespec="seconds").replace("+00:00", "Z")
    response = admin.post(
        "/admin/api/agents",
        {
            "name": AGENT_NAME,
            "ownerUserId": kasun,
            "allowedScopes": AGENT_SCOPES,
            "riskyScopes": RISKY_SCOPES,
            "redirectUris": [MEDIBOT_REDIRECT],
            "expiresAt": expires,
            "allowedResources": [RESOURCE],
        },
    )
    if response.status_code != 201:
        raise DemoError(f"registering {AGENT_NAME} failed: {problem(response)} {body_of(response).get('errors', '')}")
    created = body_of(response)
    state.agent_id = str(created["agent"]["id"])
    state.agent_client_id = created["agent"]["clientId"]
    state.agent_client_secret = created["clientSecret"]
    print(f"    registered {state.agent_client_id} (owner Kasun, ends in {AGENT_DAYS} days)")


def give_role(admin: Browser, account: Account, role: str) -> None:
    changed = admin.put(f"/admin/api/users/{account.user_id}/roles", {"roles": [role]})
    if changed.status_code not in (200, 204):
        raise DemoError(f"giving {account.email} the role {role} failed: {problem(changed)}")
    print(f"    {account.email}: {role}")


def second_step(issuer: str, account: Account, secret: str) -> str:
    """Turns on 2-step login the first time: without it the console lets nobody in. Returns the secret."""
    if secret:
        return secret
    with Browser(issuer) as browser:
        browser.login(account)
        return browser.turn_on_totp()


def add_booking_policy(admin: Browser, state: SeedState) -> None:
    if any(policy.get("name") == POLICY_NAME for policy in admin.admin_get("/admin/api/policies")):
        print("    kept as it is")
        return
    added = admin.post(
        "/admin/api/policies",
        {
            "name": POLICY_NAME,
            "type": "ACTION_APPROVAL",
            "config": {"actions": ["book_appointment"]},
            "appliesToAll": False,
            "agentIds": [state.agent_id],
            "enabled": False,
        },
    )
    if added.status_code != 201:
        raise DemoError(f"adding the policy failed: {problem(added)} {body_of(added).get('errors', '')}")
    print(f'    "{POLICY_NAME}", switched off')


def write_agent_env(state: SeedState) -> None:
    values = {
        "AGENTPASS_ISSUER": state.issuer,
        "AGENTPASS_CLIENT_ID": state.agent_client_id,
        "AGENTPASS_CLIENT_SECRET": state.agent_client_secret,
    }
    example = AGENT_ENV.with_name(".env.example")
    source = AGENT_ENV if AGENT_ENV.exists() else example
    lines = source.read_text(encoding="utf-8").splitlines()
    written = set()
    for index, line in enumerate(lines):
        name = line.split("=", 1)[0].strip()
        if name in values and not line.lstrip().startswith("#"):
            lines[index] = f"{name}={values[name]}"
            written.add(name)
    lines += [f"{name}={value}" for name, value in values.items() if name not in written]
    AGENT_ENV.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"    {relative(AGENT_ENV)}: MediBot's client id and secret")


def write_mcp_env(state: SeedState, mcp_secret: str) -> None:
    links = f"{state.kasun.user_id}=kasun,{state.nimal.user_id}=nimal"
    MCP_ENV.write_text(
        "# The MediBot tool server's settings for this demo database (written by scripts/seed_demo.py).\n"
        "# In PowerShell:  . scripts/demo-env.ps1; cd medibot/mcp-server; uv run python server.py\n"
        f'$env:AUTHORIZATION_SERVER = "{state.issuer}"\n'
        f'$env:CLIENT_SECRET = "{mcp_secret}"\n'
        f'$env:PATIENT_LINKS = "{links}"\n',
        encoding="utf-8",
    )
    MCP_COMPOSE_ENV.write_text(
        "# Written by scripts/seed_demo.py for deploy/docker-compose.demo.yml.\n"
        f"CLIENT_SECRET={mcp_secret}\n"
        f"PATIENT_LINKS={links}\n",
        encoding="utf-8",
    )
    print(f"    {relative(MCP_ENV)} and {relative(MCP_COMPOSE_ENV)}: PATIENT_LINKS={links}")


def print_next_steps(state: SeedState) -> None:
    print(
        f"""
Done. Demo accounts (password for all: {state.kasun.password}):
    Kasun (patient, owns MediBot)  {state.kasun.email}
    Nimal (the other patient)      {state.nimal.email}
    Admin (console)                {state.admin.email}
    Developer (console)            {state.developer.email}
    Auditor (console)              {state.auditor.email}
    The console needs a 2-step code: the secrets are in scripts/.demo-seed.json

Next (docs/demo/README.md has the whole run):
    1. The tool server:  . scripts/demo-env.ps1; cd medibot/mcp-server; uv run python server.py
    2. MediBot:          cd medibot/agent; uv run python medibot.py   (needs GEMINI_API_KEY in .env)
    3. On Kasun's phone: log in at {state.issuer}/login and add a passkey (Account > Passkeys)
    4. Check it all:     uv run pytest tests/e2e   (AgentPass with the dev,e2e profiles)"""
    )


def relative(path: Path) -> str:
    return str(path.relative_to(ROOT)).replace("\\", "/")


def step(number: int, title: str) -> None:
    print(f"\n{number}. {title}")


if __name__ == "__main__":
    sys.exit(main())
