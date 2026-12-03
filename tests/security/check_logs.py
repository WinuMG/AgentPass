"""Searches log files for tokens, passwords and secrets that must never be logged (Day 56).

    python tests/security/check_logs.py logs/            # every *.log, *.txt and *.json under logs/
    python tests/security/check_logs.py agentpass.log mcp.log --secret "<a client secret>"

Run it on the logs of a full demo run (AgentPass, the MediBot tool server and agent) and on a trace exported from
Tempo. It looks for:

- JWTs (access, ID and delegated tokens: "eyJ...");
- the word "password" (any case), e.g. Spring's "Using generated security password";
- bearer and Basic credentials, and OAuth form fields that carry secrets (client_secret=, code_verifier=, ...);
- TOTP set-up links (otpauth://);
- the demo's known secrets: the dev clients' secrets, every password and secret in scripts/.demo-seed.json (the demo
  accounts' passwords, the admin's 2-step secret, MediBot's client secret), AGENTPASS_MASTER_KEY and CLIENT_SECRET
  from the environment, and every --secret given.

Each hit is printed as file:line with the secret masked (first 4 characters only). Exit code 1 if anything was found,
0 if the logs are clean.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import sys
from pathlib import Path

PATTERNS: dict[str, re.Pattern[str]] = {
    "JWT": re.compile(r"eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]*"),
    "password": re.compile(r"password", re.IGNORECASE),
    "bearer credential": re.compile(r"\bBearer\s+[A-Za-z0-9._~+/=-]{16,}"),
    "basic credential": re.compile(r"\bBasic\s+[A-Za-z0-9+/]{16,}={0,2}"),
    "secret form field": re.compile(
        r"\b(client_secret|code_verifier|refresh_token|subject_token|actor_token|auth_req_id)=[^&\s\"']{8,}"
    ),
    "TOTP set-up link": re.compile(r"otpauth://\S+"),
}

# Dev and demo values (DevDataLoader, scripts/seed_demo.py): they must not show up either.
KNOWN_SECRETS = ["test-secret", "bench-secret", "medibot-mcp-secret"]
DEMO_SEED = Path(__file__).resolve().parents[2] / "scripts" / ".demo-seed.json"
SECRET_ENV = ["AGENTPASS_MASTER_KEY", "CLIENT_SECRET", "AGENT_CLIENT_SECRET"]
SUFFIXES = {".log", ".txt", ".json", ".out", ".err"}


def seed_secrets(path: Path = DEMO_SEED) -> list[str]:
    """Every value under a key that names a password or secret in the demo's seed file, if there is one."""
    if not path.is_file():
        return []
    found: list[str] = []

    def walk(node: object, key: str = "") -> None:
        if isinstance(node, dict):
            for k, v in node.items():
                walk(v, k)
        elif isinstance(node, list):
            for v in node:
                walk(v, key)
        elif isinstance(node, str) and re.search("secret|password", key, re.IGNORECASE):
            found.append(node)

    walk(json.loads(path.read_text(encoding="utf-8")))
    return found


def files_in(paths: list[str]) -> list[Path]:
    found: list[Path] = []
    for name in paths:
        path = Path(name)
        if path.is_dir():
            found.extend(sorted(p for p in path.rglob("*") if p.is_file() and p.suffix.lower() in SUFFIXES))
        elif path.is_file():
            found.append(path)
        else:
            raise SystemExit(f"No such file or directory: {name}")
    return found


def mask(text: str) -> str:
    return text[:4] + "..." if len(text) > 4 else "..."


def scan(path: Path, secrets: list[str]) -> list[str]:
    hits = []
    with path.open(encoding="utf-8", errors="replace") as lines:
        for number, line in enumerate(lines, start=1):
            for name, pattern in PATTERNS.items():
                for match in pattern.finditer(line):
                    hits.append(f"{path}:{number}: {name}: {mask(match.group(0))}")
            for secret in secrets:
                if secret in line:
                    hits.append(f"{path}:{number}: known secret: {mask(secret)}")
    return hits


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("paths", nargs="+", help="log files, or folders to search for *.log, *.txt, *.json")
    parser.add_argument("--secret", action="append", default=[], help="a secret value that must not appear")
    args = parser.parse_args()

    candidates = KNOWN_SECRETS + seed_secrets() + [os.environ.get(n, "") for n in SECRET_ENV] + args.secret
    secrets = sorted({s for s in candidates if len(s) >= 6})
    files = files_in(args.paths)
    hits = [hit for path in files for hit in scan(path, secrets)]
    for hit in hits:
        print(hit)
    if hits:
        print(f"FOUND {len(hits)} possible secret(s) in {len(files)} file(s). Fix the logging, never the check.")
        return 1
    print(f"OK: no tokens, passwords or secrets in {len(files)} file(s).")
    return 0


if __name__ == "__main__":
    sys.exit(main())
