"""Tool-to-scope mapping and protected resource metadata (project documentation, Sections 7.5 and 8.1)."""

from __future__ import annotations

from settings import Settings

_DEFAULTS = Settings.from_env()
RESOURCE = _DEFAULTS.resource
AUTHORIZATION_SERVER = _DEFAULTS.authorization_server

# Every MCP tool and the one scope its access token must carry.
TOOL_SCOPES: dict[str, str] = {
    "search_doctors": "doctors:read",
    "book_appointment": "appointments:book",
    "order_medicine": "medicine:order",
    "pay": "payments:write",  # risky: AgentPass only issues it after CIBA approval
    "get_patient_record": "records:read",
}


def protected_resource_metadata(settings: Settings | None = None) -> dict:
    """Body of GET /.well-known/oauth-protected-resource (RFC 9728)."""
    settings = settings or _DEFAULTS
    return {
        "resource": settings.resource,
        "authorization_servers": [settings.authorization_server],
        "scopes_supported": sorted(set(TOOL_SCOPES.values())),
        "bearer_methods_supported": ["header"],
        "resource_name": "MediBot tools",
    }


def is_allowed(tool: str, granted_scopes: str) -> bool:
    """True when the space-separated scope claim contains the scope the tool needs."""
    required = TOOL_SCOPES.get(tool)
    return required is not None and required in granted_scopes.split()
