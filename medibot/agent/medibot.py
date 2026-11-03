"""MediBot LangGraph agent (week 16 of the plan).

Flow: log the user in through AgentPass, exchange tokens (RFC 8693) for a narrow delegated token,
call MCP tools with it, and fall back to CIBA (/bc-authorize) for risky scopes such as payments:write.
"""

import os

from dotenv import load_dotenv


def main() -> None:
    load_dotenv()
    print("MediBot agent scaffold")
    print("  AgentPass issuer:", os.getenv("AGENTPASS_ISSUER", "<unset>"))
    print("  MCP server:      ", os.getenv("MEDIBOT_MCP_URL", "<unset>"))


if __name__ == "__main__":
    main()
