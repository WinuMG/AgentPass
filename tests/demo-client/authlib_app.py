"""The same login as app.py, done by a standard OpenID Connect library (Authlib) that knows nothing about
AgentPass.

Only the discovery URL, the client id and the secret are configured. Authlib reads every endpoint from the
discovery document and checks the ID token itself: ES256 signature from jwks_uri, iss, aud, exp, nonce and
at_hash, plus the state and the RFC 9207 iss parameter of the authorization answer. If AgentPass broke the
standard anywhere, the login below fails with Authlib's error.

    uv run authlib_app.py   # http://localhost:3000 (stop app.py first: same port, same redirect URI)
"""

from __future__ import annotations

import json
import os
import secrets

from authlib.integrations.base_client.errors import OAuthError
from authlib.integrations.flask_client import OAuth
from flask import Flask, render_template_string, url_for

ISSUER = os.environ.get("AGENTPASS_ISSUER", "http://localhost:8080")


def create_app() -> Flask:
    app = Flask(__name__)
    app.secret_key = os.environ.get("FLASK_SECRET_KEY") or secrets.token_bytes(32)
    app.config.update(
        # Cookies on localhost are shared by every port: pick a name that cannot clash with AgentPass's.
        SESSION_COOKIE_NAME="authlib_demo_session",
        SESSION_COOKIE_SAMESITE="Lax",
        SESSION_COOKIE_HTTPONLY=True,
    )

    oauth = OAuth(app)
    oauth.register(
        name="provider",
        server_metadata_url=f"{ISSUER}/.well-known/openid-configuration",
        client_id=os.environ.get("CLIENT_ID", "test-app"),
        client_secret=os.environ.get("CLIENT_SECRET", "test-secret"),
        client_kwargs={"scope": "openid email", "code_challenge_method": "S256"},
    )

    @app.get("/")
    def login():
        return oauth.provider.authorize_redirect(url_for("callback", _external=True))

    @app.get("/callback")
    def callback():
        try:
            token = oauth.provider.authorize_access_token()  # checks state, iss, the ID token and its nonce
            userinfo = oauth.provider.userinfo(token=token)  # GET userinfo_endpoint with the access token
        except OAuthError as error:
            return render_template_string(PAGE, error=f"{error.error}: {error.description}"), 400
        return render_template_string(PAGE, id_token=token["userinfo"], userinfo=userinfo, json=json)

    return app


PAGE = """<!doctype html>
<title>Authlib client · AgentPass</title>
<h1>Authlib client</h1>
{% if error %}
  <p class="bad" style="color:#8a1c1c">{{ error }}</p>
{% else %}
  <p class="ok" style="color:#0e5a1b"><strong>Authlib logged in</strong> (ID token checked by the library)</p>
  <p>User id: <strong id="user-id">{{ id_token.sub }}</strong></p>
  <p>Email: <strong id="email">{{ userinfo.email }}</strong></p>
  <h2>ID token claims</h2>
  <pre id="id-token">{{ json.dumps(id_token, indent=2, sort_keys=True, default=str) }}</pre>
  <h2>/userinfo</h2>
  <pre id="userinfo">{{ json.dumps(userinfo, indent=2, sort_keys=True) }}</pre>
{% endif %}
<p><a href="/">Log in again</a></p>
"""


if __name__ == "__main__":
    create_app().run(host="127.0.0.1", port=int(os.environ.get("PORT", "3000")), debug=False)
