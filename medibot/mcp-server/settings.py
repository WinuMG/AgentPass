"""Settings of the MediBot MCP server, read once from the environment.

- RESOURCE: this server's name as an API (RFC 8707 resource indicator). Tokens must carry it in "aud"; it is
  also what agents are registered with in AgentPass and what agentpass.resources lists.
- AUTHORIZATION_SERVER: AgentPass's issuer URL, exactly as it appears in "iss".
- PUBLIC_URL: where this server can really be reached. Clients are sent to PUBLIC_URL/.well-known/... for the
  metadata. In production it is the same as RESOURCE; locally the name is https://mcp.medibot.local while the
  server runs on http://localhost:8000.
- JWKS_URL: AgentPass's public keys (default AUTHORIZATION_SERVER/jwks.json).
- HOST and PORT: where to listen (default 127.0.0.1:8000, so only this computer can call it).
"""

from __future__ import annotations

import os
from dataclasses import dataclass
from urllib.parse import urlsplit


@dataclass(frozen=True)
class Settings:
    resource: str = "https://mcp.medibot.local"
    authorization_server: str = "http://localhost:8080"
    public_url: str = "http://localhost:8000"
    jwks_url: str = ""
    host: str = "127.0.0.1"
    port: int = 8000

    def __post_init__(self) -> None:
        for name in ("resource", "authorization_server", "public_url"):
            value = getattr(self, name)
            parts = urlsplit(value)
            if parts.scheme not in ("http", "https") or not parts.netloc or parts.fragment or parts.query:
                raise ValueError(f"{name.upper()} must be a plain http(s) URL, not {value!r}")
        if not self.jwks_url:
            object.__setattr__(self, "jwks_url", self.authorization_server.rstrip("/") + "/jwks.json")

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
        )
