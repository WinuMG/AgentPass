"""Talking to AgentPass: discovery, keys, the login (authorization code + PKCE), and checking tokens.

The login follows tests/demo-client/app.py, which is the tested reference:
- PKCE S256, a one-time `state` and a `nonce`, all kept on this server (never in the browser);
- the answer must carry RFC 9207 `iss` equal to our issuer (no mix-up with another server);
- the ID token is checked here (ES256 only, iss, aud, exp, nonce, at_hash), and so is the access token's header
  and claims. The email for CIBA comes from the checked ID token, never from what someone types.

Every call to AgentPass proves who MediBot is with its client secret (HTTP Basic, form-encoded as RFC 6749 2.3.1
says). The secret and the tokens are never logged.
"""

from __future__ import annotations

import asyncio
import base64
import hashlib
import secrets
import threading
import time
from dataclasses import dataclass
from typing import Any
from urllib.parse import quote, urlencode

import httpx
import jwt

from settings import Settings

TOKEN_EXCHANGE_GRANT = "urn:ietf:params:oauth:grant-type:token-exchange"
CIBA_GRANT = "urn:openid:params:grant-type:ciba"
ACCESS_TOKEN_TYPE = "urn:ietf:params:oauth:token-type:access_token"

METADATA_TTL_SECONDS = 300
PENDING_LOGIN_TTL_SECONDS = 300
MAX_PENDING_LOGINS = 1000
KEYS_MIN_REFRESH_SECONDS = 60
CLOCK_LEEWAY_SECONDS = 30


class AgentPassError(Exception):
    """AgentPass refused a request, or could not be reached. `error` is the OAuth error code (or a short word of
    ours such as "unreachable"); the message is safe to show."""

    def __init__(self, error: str, description: str = "", status: int = 0) -> None:
        super().__init__(f"{error}: {description}" if description else error)
        self.error = error
        self.description = description
        self.status = status


class TokenRejected(AgentPassError):
    """A token failed our own checks."""

    def __init__(self, description: str) -> None:
        super().__init__("token_rejected", description)


@dataclass(frozen=True)
class ProviderMetadata:
    issuer: str
    authorization_endpoint: str
    token_endpoint: str
    jwks_uri: str
    backchannel_authentication_endpoint: str | None
    grant_types_supported: tuple[str, ...]


@dataclass(frozen=True)
class Login:
    """Who logged in, from checked tokens. `access_token` is the subject token for Token Exchange."""

    sub: str
    email: str
    access_token: str
    expires_at: float


@dataclass(frozen=True)
class PendingLogin:
    code_verifier: str
    nonce: str
    started: float


def b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def make_pkce() -> tuple[str, str]:
    """A random code_verifier (64 chars, RFC 7636 alphabet) and its S256 code_challenge."""
    verifier = secrets.token_urlsafe(48)
    return verifier, b64url(hashlib.sha256(verifier.encode("ascii")).digest())


def at_hash(access_token: str) -> str:
    """OIDC Core 3.1.3.6: left half of SHA-256 of the access token, Base64-URL."""
    digest = hashlib.sha256(access_token.encode("ascii")).digest()
    return b64url(digest[: len(digest) // 2])


def basic_auth(client_id: str, client_secret: str) -> str:
    """RFC 6749 2.3.1: both parts form-encoded before Base64."""
    raw = f"{quote(client_id, safe='')}:{quote(client_secret, safe='')}".encode()
    return "Basic " + base64.b64encode(raw).decode("ascii")


class PendingLogins:
    """Logins between the redirect to /authorize and the callback, keyed by state. Each can be taken once and
    expires after a few minutes. At most `max_entries` wait at once (the oldest go first), so a flood of /login
    calls cannot grow memory without end."""

    def __init__(self, ttl_seconds: float = PENDING_LOGIN_TTL_SECONDS, max_entries: int = MAX_PENDING_LOGINS) -> None:
        self._ttl = ttl_seconds
        self._max = max_entries
        self._entries: dict[str, PendingLogin] = {}
        self._lock = threading.Lock()

    def put(self, state: str, login: PendingLogin) -> None:
        with self._lock:
            now = time.monotonic()
            self._entries = {s: p for s, p in self._entries.items() if now - p.started < self._ttl}
            while len(self._entries) >= self._max:
                oldest = min(self._entries, key=lambda s: self._entries[s].started)
                del self._entries[oldest]
            self._entries[state] = login

    def take(self, state: str) -> PendingLogin | None:
        with self._lock:
            login = self._entries.pop(state, None)
        if login is None or time.monotonic() - login.started >= self._ttl:
            return None
        return login


class AgentPass:
    """One AgentPass server: discovery and keys are cached; every call carries MediBot's client secret."""

    def __init__(self, settings: Settings, http: httpx.AsyncClient) -> None:
        self.settings = settings
        self.http = http
        self._auth = basic_auth(settings.client_id, settings.client_secret)
        self._metadata: ProviderMetadata | None = None
        self._metadata_at = 0.0
        self._keys: dict[str, Any] = {}
        self._keys_at = float("-inf")
        self._lock = asyncio.Lock()

    # Discovery and keys

    async def metadata(self) -> ProviderMetadata:
        async with self._lock:
            if self._metadata is None or time.monotonic() - self._metadata_at >= METADATA_TTL_SECONDS:
                self._metadata = await self._fetch_metadata()
                self._metadata_at = time.monotonic()
            return self._metadata

    async def _fetch_metadata(self) -> ProviderMetadata:
        issuer = self.settings.issuer
        document = await self._get_json(f"{issuer}/.well-known/openid-configuration", "discovery")
        # OIDC Discovery 4.3: the document must describe exactly the issuer we were configured with.
        if document.get("issuer") != issuer:
            raise AgentPassError("bad_discovery", f"issuer is {document.get('issuer')!r}, not {issuer!r}")
        for key in ("authorization_endpoint", "token_endpoint", "jwks_uri"):
            if not isinstance(document.get(key), str):
                raise AgentPassError("bad_discovery", f"no {key}")
        if "S256" not in document.get("code_challenge_methods_supported", []):
            raise AgentPassError("bad_discovery", "PKCE S256 is not supported")
        return ProviderMetadata(
            issuer=issuer,
            authorization_endpoint=document["authorization_endpoint"],
            token_endpoint=document["token_endpoint"],
            jwks_uri=document["jwks_uri"],
            backchannel_authentication_endpoint=document.get("backchannel_authentication_endpoint"),
            grant_types_supported=tuple(document.get("grant_types_supported", [])),
        )

    async def _signing_key(self, token: str) -> Any:
        try:
            kid = jwt.get_unverified_header(token).get("kid")
        except jwt.PyJWTError as error:
            raise TokenRejected("not a JWT") from error
        async with self._lock:
            # An unknown key id downloads the keys at most once a minute: random kids cannot make us hammer
            # AgentPass.
            if kid not in self._keys and time.monotonic() - self._keys_at >= KEYS_MIN_REFRESH_SECONDS:
                self._keys_at = time.monotonic()
                jwks_uri = (self._metadata or await self._fetch_metadata()).jwks_uri
                document = await self._get_json(jwks_uri, "jwks")
                try:
                    key_set = jwt.PyJWKSet.from_dict(document)
                except jwt.PyJWTError as error:
                    raise AgentPassError("bad_jwks", "the key set cannot be read") from error
                self._keys = {key.key_id: key for key in key_set.keys if key.key_id}
            key = self._keys.get(kid)
        if key is None:
            raise TokenRejected(f"unknown signing key {kid!r}")
        return key

    # The login

    async def authorization_url(self, state: str, nonce: str, code_challenge: str) -> str:
        provider = await self.metadata()
        query = urlencode(
            {
                "response_type": "code",
                "client_id": self.settings.client_id,
                "redirect_uri": self.settings.redirect_uri,
                "scope": self.settings.login_scope,
                "state": state,
                "nonce": nonce,
                "code_challenge": code_challenge,
                "code_challenge_method": "S256",
            }
        )
        return f"{provider.authorization_endpoint}?{query}"

    async def finish_login(self, code: str, pending: PendingLogin) -> Login:
        """Swaps the code for tokens and checks them. Raises AgentPassError (or TokenRejected)."""
        provider = await self.metadata()
        body = await self.post_form(
            provider.token_endpoint,
            {
                "grant_type": "authorization_code",
                "code": code,
                "redirect_uri": self.settings.redirect_uri,
                "code_verifier": pending.code_verifier,
            },
        )
        access_token = body.get("access_token")
        id_token = body.get("id_token")
        if not isinstance(access_token, str) or not isinstance(id_token, str):
            raise AgentPassError("bad_token_response", "no access_token or id_token")
        claims = await self.verify(
            access_token, "at+jwt", self.settings.client_id, ["exp", "iat", "iss", "aud", "sub", "jti"]
        )
        id_claims = await self.verify(id_token, "JWT", self.settings.client_id, ["exp", "iat", "iss", "aud", "sub"])
        nonce = id_claims.get("nonce")
        if not isinstance(nonce, str) or not secrets.compare_digest(nonce.encode(), pending.nonce.encode()):
            raise TokenRejected("the ID token's nonce is not this login's")
        if "at_hash" in id_claims and id_claims["at_hash"] != at_hash(access_token):
            raise TokenRejected("at_hash does not match the access token")
        if claims["sub"] != id_claims["sub"]:
            raise TokenRejected("the access token and the ID token are about different people")
        if "act" in claims:
            raise TokenRejected("the login token must be the person's own, not a delegated one")
        email = id_claims.get("email")
        if not isinstance(email, str) or "@" not in email:
            raise TokenRejected("the ID token has no email (is 'email' in LOGIN_SCOPE and allowed?)")
        return Login(sub=claims["sub"], email=email, access_token=access_token, expires_at=float(claims["exp"]))

    async def verify(self, token: str, typ: str, audience: str, required: list[str]) -> dict[str, Any]:
        """Signature (ES256 only, never the token's own "alg"), iss, aud, exp and typ."""
        key = await self._signing_key(token)
        try:
            claims = jwt.decode(
                token,
                key.key,
                algorithms=["ES256"],
                audience=audience,
                issuer=self.settings.issuer,
                options={"require": required},
                leeway=CLOCK_LEEWAY_SECONDS,
            )
        except jwt.PyJWTError as error:
            raise TokenRejected(type(error).__name__) from error
        header_typ = str(jwt.get_unverified_header(token).get("typ", ""))
        if header_typ.lower() != typ.lower():
            raise TokenRejected(f"expected typ {typ}, got {header_typ!r}")
        return claims

    # Plain calls

    async def post_form(self, url: str, form: dict[str, str]) -> dict[str, Any]:
        """POST with MediBot's credentials; the JSON body on 200, else AgentPassError with the OAuth error."""
        try:
            response = await self.http.post(
                url, data=form, headers={"Authorization": self._auth, "Accept": "application/json"}
            )
        except httpx.HTTPError as error:
            raise AgentPassError("unreachable", f"AgentPass could not be reached ({type(error).__name__})") from error
        body = _json(response)
        if response.status_code != 200:
            raise AgentPassError(
                str(body.get("error") or f"http_{response.status_code}"),
                str(body.get("error_description") or ""),
                response.status_code,
            )
        return body

    async def _get_json(self, url: str, what: str) -> dict[str, Any]:
        try:
            response = await self.http.get(url, headers={"Accept": "application/json"})
        except httpx.HTTPError as error:
            raise AgentPassError("unreachable", f"{what}: {type(error).__name__}") from error
        if response.status_code != 200:
            raise AgentPassError("unreachable", f"{what} answered {response.status_code}")
        return _json(response)


def _json(response: httpx.Response) -> dict[str, Any]:
    try:
        body = response.json()
    except ValueError:
        return {}
    return body if isinstance(body, dict) else {}
