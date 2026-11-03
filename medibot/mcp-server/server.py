"""MediBot MCP server: a resource server that checks AgentPass tokens before every tool call.

Built in week 15 of the plan. On each call it must verify the JWT signature via AgentPass's JWKS,
then check iss, aud (== scopes.RESOURCE), exp and the tool's required scope.
"""

from scopes import protected_resource_metadata


def main() -> None:
    print("MediBot MCP server scaffold. Protected resource metadata:")
    print(protected_resource_metadata())


if __name__ == "__main__":
    main()
