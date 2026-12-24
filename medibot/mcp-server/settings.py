"""Settings of the MediBot MCP server, read once from the environment.

- RESOURCE: this server's name as an API (RFC 8707 resource indicator). Tokens must carry it in "aud"; it is
  also what agents are registered with in AgentPass and what agentpass.resources lists.
- AUTHORIZATION_SERVER: AgentPass's issuer URL, exactly as it appears in "iss".
- PUBLIC_URL: where this server can really be reached. Clients are sent to PUBLIC_URL/.well-known/... for the
  metadata. In production it is the same as RESOURCE; locally the name is https://mcp.medibot.local while the
  server runs on http://localhost:8000.
- JWKS_URL: AgentPass's public keys (default AUTHORIZATION_SERVER/jwks.json).
- HOST and PORT: where to listen (default 127.0.0.1:8000, so only this computer can call it).
- CLIENT_ID and CLIENT_SECRET: this server's own AgentPass client (default id medibot-mcp), a trusted API. It
  uses them to ask INTROSPECTION_URL whether a payment token is still good, and to report each allowed and
  blocked call to AUDIT_URL. Without a secret nothing can be reported, so book_appointment, order_medicine,
  pay and get_patient_record refuse every call.
- INTROSPECT_TOOLS: tools that ask AgentPass's /introspect on every call, e.g.
  "book_appointment,order_medicine". Tokens are otherwise checked here only, so a token whose consent was
  revoked keeps working until it expires (at most 5 minutes). Listed tools see a revocation at once, at the
  price of one call to AgentPass each; they need CLIENT_SECRET. pay always asks, so it is not listed. Empty by
  default.
- PATIENT_LINKS: which demo record belongs to which AgentPass account, as "<sub>=kasun,<sub>=nimal". Account
  ids differ in every database, so they cannot be written into data.py.
"""

from __future__ import annotations

import os
from dataclasses import dataclass, field
from typing import Any
from urllib.parse import urlsplit

import httpx

LOOPBACK_HOSTS = {"localhost", "127.0.0.1", "::1"}


@dataclass(frozen=True)
class Settings:
    resource: str = "https://mcp.medibot.local"
    authorization_server: str = "http://localhost:8080"
    public_url: str = "http://localhost:8000"
    jwks_url: str = ""
    host: str = "127.0.0.1"
    port: int = 8000
    client_id: str = "medibot-mcp"
    client_secret: str = field(default="", repr=False)
    introspection_url: str = ""
    audit_url: str = ""
    patient_links: dict[str, str] = field(default_factory=dict, hash=False)
    introspect_tools: frozenset[str] = frozenset()

    def __post_init__(self) -> None:
        base = self.authorization_server.rstrip("/")
        for name, default in (
            ("jwks_url", base + "/jwks.json"),
            ("introspection_url", base + "/introspect"),
            ("audit_url", base + "/audit/events"),
        ):
            if not getattr(self, name):
                object.__setattr__(self, name, default)
        for name in ("resource", "authorization_server", "public_url", "introspection_url", "audit_url"):
            _require_plain_url(name, getattr(self, name))
        # Unknown tool names are refused by server.create_app, which knows the tools.
        if "pay" in self.introspect_tools:
            raise ValueError("INTROSPECT_TOOLS: pay always asks AgentPass; leave it out")
        if self.introspect_tools and not self.client_secret:
            raise ValueError(
                "INTROSPECT_TOOLS needs CLIENT_SECRET: asking AgentPass is for trusted APIs only"
            )
        if self.client_secret:
            # The secret goes to these two addresses with every call: never in clear text over a network.
            for name in ("introspection_url", "audit_url"):
                parts = urlsplit(getattr(self, name))
                if parts.scheme != "https" and parts.hostname not in LOOPBACK_HOSTS:
                    raise ValueError(f"{name.upper()} must use https (plain http only for localhost)")

    @property
    def metadata_url(self) -> str:
        """Where clients find this server's protected resource metadata (RFC 9728)."""
        return self.public_url.rstrip("/") + "/.well-known/oauth-protected-resource"

    @classmethod
    def from_env(cls) -> Settings:
        return cls(
            resource=os.getenv("RESOURCE", cls.resource),
            authorization_server=os.getenv("AUTHORIZATION_SERVER", cls.authorization_server),
            public_url=os.getenv("PUBLIC_URL", cls.public_url),
            jwks_url=os.getenv("JWKS_URL", ""),
            host=os.getenv("HOST", cls.host),
            port=int(os.getenv("PORT", str(cls.port))),
            client_id=os.getenv("CLIENT_ID", cls.client_id),
            client_secret=os.getenv("CLIENT_SECRET", ""),
            introspection_url=os.getenv("INTROSPECTION_URL", ""),
            audit_url=os.getenv("AUDIT_URL", ""),
            patient_links=parse_patient_links(os.getenv("PATIENT_LINKS", "")),
            introspect_tools=frozenset(
                name.strip() for name in os.getenv("INTROSPECT_TOOLS", "").split(",") if name.strip()
            ),
        )


def parse_patient_links(text: str) -> dict[str, str]:
    """ "<sub>=kasun,<sub>=nimal" as {sub: record key}. One account, one record, and the other way round."""
    links: dict[str, str] = {}
    for pair in filter(None, (part.strip() for part in text.split(","))):
        sub, separator, record = (part.strip() for part in pair.partition("="))
        if not separator or not sub or not record:
            raise ValueError(f"PATIENT_LINKS: {pair!r} is not <sub>=<record>")
        if sub in links or record in links.values():
            raise ValueError(f"PATIENT_LINKS: {pair!r} repeats an account or a record")
        links[sub] = record
    return links


def _require_plain_url(name: str, value: str) -> None:
    parts = urlsplit(value)
    if parts.scheme not in ("http", "https") or not parts.netloc or parts.fragment or parts.query:
        raise ValueError(f"{name.upper()} must be a plain http(s) URL, not {value!r}")


def authorization_server_problem(settings: Settings, fetch: Any = None) -> str | None:
    """Why tokens from AgentPass would all be refused, or None: AgentPass cannot be reached, or the issuer
    it announces is not AUTHORIZATION_SERVER (then every token's "iss" differs). Checked once at startup, so
    a wrong port shows as one clear line instead of a 401 for every call."""
    url = settings.authorization_server.rstrip("/") + "/.well-known/oauth-authorization-server"
    try:
        document = (fetch or _get_json)(url)
    except (httpx.HTTPError, ValueError) as error:
        return (
            f"AgentPass is not answering at {url} ({type(error).__name__}): every token is refused until"
            " it does. Is AgentPass running, and is AUTHORIZATION_SERVER its address?"
        )
    issuer = document.get("issuer") if isinstance(document, dict) else None
    if issuer != settings.authorization_server:
        return (
            f"AUTHORIZATION_SERVER is {settings.authorization_server} but AgentPass says its issuer is"
            f" {issuer}: every token will be refused (iss). Set AUTHORIZATION_SERVER={issuer}"
        )
    return None


def _get_json(url: str) -> Any:
    response = httpx.get(url, timeout=3, follow_redirects=False)
    response.raise_for_status()
    return response.json()
