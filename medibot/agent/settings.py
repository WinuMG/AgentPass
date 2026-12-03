"""Settings of the MediBot agent, read once from the environment (and from .env, which is never committed).

- AGENTPASS_ISSUER: AgentPass's issuer URL, exactly as in "iss" (every endpoint comes from its discovery document).
- AGENTPASS_CLIENT_ID / AGENTPASS_CLIENT_SECRET: MediBot's agent client, made on the console's Agents page.
- REDIRECT_URI: where AgentPass sends Kasun back after login; must be registered on the agent.
- LOGIN_SCOPE: what Kasun is asked to allow. The tool scopes must be in it: Token Exchange only gives scopes the
  person allowed. payments:write is not in it on purpose: a payment is approved one at a time on the phone (CIBA).
- MEDIBOT_RESOURCE: the tools' name as an API (RFC 8707); every delegated token is made for it ("aud").
- MEDIBOT_MCP_URL: where the MCP tool server really runs.
- GEMINI_API_KEY / MEDIBOT_MODEL: the AI model (Google Gemini; a key from https://aistudio.google.com/apikey).
- HOST / PORT: where this web app listens (default 127.0.0.1:3001, only this computer).
"""

from __future__ import annotations

import os
from dataclasses import dataclass, field
from urllib.parse import urlsplit

LOOPBACK_HOSTS = {"localhost", "127.0.0.1", "::1"}
DEFAULT_LOGIN_SCOPE = "openid email doctors:read appointments:book medicine:order records:read"


@dataclass(frozen=True)
class Settings:
    issuer: str = "http://localhost:8080"
    client_id: str = ""
    client_secret: str = field(default="", repr=False)
    redirect_uri: str = "http://localhost:3001/callback"
    login_scope: str = DEFAULT_LOGIN_SCOPE
    resource: str = "https://mcp.medibot.local"
    mcp_url: str = "http://localhost:8000/mcp"
    gemini_api_key: str = field(default="", repr=False)
    model: str = "gemini-3.5-flash"
    host: str = "127.0.0.1"
    port: int = 3001

    def __post_init__(self) -> None:
        if not self.client_id or not self.client_secret:
            raise ValueError("AGENTPASS_CLIENT_ID and AGENTPASS_CLIENT_SECRET are required (see .env.example)")
        for name in ("issuer", "redirect_uri", "resource", "mcp_url"):
            value = getattr(self, name)
            parts = urlsplit(value)
            if parts.scheme not in ("http", "https") or not parts.netloc or parts.fragment:
                raise ValueError(f"{name.upper()} must be a plain http(s) URL, not {value!r}")
        # The client secret and the person's tokens travel to these: never in clear text over a network.
        for name in ("issuer", "redirect_uri", "mcp_url"):
            parts = urlsplit(getattr(self, name))
            if parts.scheme != "https" and parts.hostname not in LOOPBACK_HOSTS:
                raise ValueError(f"{name.upper()} must use https (plain http only for localhost)")
        if "payments:write" in self.login_scope.split():
            raise ValueError("LOGIN_SCOPE must not hold payments:write: payments are approved one by one (CIBA)")

    @property
    def secure_cookies(self) -> bool:
        return urlsplit(self.redirect_uri).scheme == "https"

    @classmethod
    def from_env(cls) -> Settings:
        return cls(
            issuer=os.getenv("AGENTPASS_ISSUER", cls.issuer).rstrip("/"),
            client_id=os.getenv("AGENTPASS_CLIENT_ID", ""),
            client_secret=os.getenv("AGENTPASS_CLIENT_SECRET", ""),
            redirect_uri=os.getenv("REDIRECT_URI", cls.redirect_uri),
            login_scope=os.getenv("LOGIN_SCOPE", cls.login_scope),
            resource=os.getenv("MEDIBOT_RESOURCE", cls.resource),
            mcp_url=os.getenv("MEDIBOT_MCP_URL", cls.mcp_url),
            gemini_api_key=os.getenv("GEMINI_API_KEY", ""),
            model=os.getenv("MEDIBOT_MODEL", cls.model),
            host=os.getenv("HOST", cls.host),
            port=int(os.getenv("PORT", str(cls.port))),
        )
