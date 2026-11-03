# MediBot MCP server

Resource server exposing `search_doctors`, `book_appointment`, `order_medicine`, `pay` and `get_patient_record`.
Every call is checked against an AgentPass access token (signature via JWKS, `iss`, `aud`, `exp`, scope).

```bash
uv sync
uv run python server.py
uv run pytest
```
