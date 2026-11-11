"""The Authlib client must stay free of AgentPass-specific code: that is what makes it a standards test."""

import re
from pathlib import Path

import authlib_app

SOURCE = Path(authlib_app.__file__).read_text(encoding="utf-8")
CODE = re.sub(r'"""[\s\S]*?"""', "", SOURCE)  # docstrings may explain; only the code must stay generic


def test_no_endpoint_is_hard_coded():
    for path in ("/authorize", "/token", "/userinfo", "/jwks", "/revoke", "/introspect"):
        assert path not in CODE, f"{path} must come from discovery, not from the code"


def test_only_the_discovery_url_is_configured():
    client = authlib_app.create_app().extensions["authlib.integrations.flask_client"].provider

    assert client._server_metadata_url == "http://localhost:8080/.well-known/openid-configuration"
    assert client.authorize_url is None
    assert client.access_token_url is None
    assert client.client_kwargs == {"scope": "openid email", "code_challenge_method": "S256"}
