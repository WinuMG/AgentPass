"""Checks the AgentPass access token of every request before any tool can run.

A token is accepted only when ALL of these hold:

- it is a JWT signed with ES256 by one of AgentPass's keys (from JWKS_URL). Only ES256 is allowed, so "alg:
  none" and the HS256-with-the-public-key trick are refused before any key is used;
- its header says "typ: at+jwt": an ID token is never an access token;
- "iss" is exactly AUTHORIZATION_SERVER and "aud" contains this server's RESOURCE: a token for any other API
  is worthless here;
- it has not expired (30 seconds of clock difference allowed) and has every claim the tools rely on.

Tokens are checked locally, so a revoked token works until it expires (at most 5 minutes: agent tokens). Tools that move
money ask AgentPass instead (pay calls /introspect).
"""

from __future__ import annotations

import logging
import threading
import time
from typing import Any

import anyio.to_thread
import httpx
import jwt
from mcp.server.auth.provider import AccessToken

from settings import Settings

LOG = logging.getLogger("medibot.auth")

MAX_TOKEN_LENGTH = 8192
LEEWAY_SECONDS = 30
REQUIRED_CLAIMS = ["exp", "iat", "iss", "aud", "sub", "scope", "client_id", "jti"]
ACCESS_TOKEN_TYPES = {"at+jwt", "application/at+jwt"}


class KeySet:
    """AgentPass's public keys, cached. A key id nobody knows causes at most one download per minute, so
    random tokens cannot make this server hammer AgentPass."""

    def __init__(
        self, jwks_url: str, *, max_age: float = 300, min_refetch: float = 60, fetch: Any = None
    ) -> None:
        self._url = jwks_url
        self._max_age = max_age
        self._min_refetch = min_refetch
        self._fetch = fetch or self._download
        self._keys: dict[str, Any] = {}
        self._fetched_at = float("-inf")
        self._lock = threading.Lock()

    def key(self, kid: str) -> Any | None:
        with self._lock:
            now = time.monotonic()
            stale = now - self._fetched_at > self._max_age
            if stale or (kid not in self._keys and now - self._fetched_at >= self._min_refetch):
                # Counted as a fetch even when it fails, so an AgentPass outage is not met with a download per
                # request.
                self._fetched_at = now
                self._keys = self._parse(self._fetch())
            return self._keys.get(kid)

    def _download(self) -> dict:
        response = httpx.get(self._url, timeout=5, follow_redirects=False)
        response.raise_for_status()
        return response.json()

    @staticmethod
    def _parse(document: dict) -> dict[str, Any]:
        keys = {}
        for jwk in jwt.PyJWKSet.from_dict(document).keys:
            # Only signing keys for ES256 (P-256) count.
            if jwk.key_id and jwk.key_type == "EC" and jwk.public_key_use in (None, "sig"):
                keys[jwk.key_id] = jwk.key
        return keys


class InvalidToken(Exception):
    """Why a token was refused; logged, never shown to the caller."""


class AgentPassTokenVerifier:
    """The MCP SDK's TokenVerifier for AgentPass access tokens."""

    def __init__(self, settings: Settings, keys: KeySet | None = None) -> None:
        self._settings = settings
        self._keys = keys or KeySet(settings.jwks_url)

    async def verify_token(self, token: str) -> AccessToken | None:
        try:
            claims = await anyio.to_thread.run_sync(self.decode, token)
        except (InvalidToken, jwt.PyJWTError, httpx.HTTPError, ValueError) as error:
            # The reason helps the operator; the token itself is never logged.
            LOG.info(
                "Token refused: %s", type(error).__name__ if not isinstance(error, InvalidToken) else error
            )
            return None
        return AccessToken(
            token=token,
            client_id=claims["client_id"],
            scopes=claims["scope"].split(),
            expires_at=int(claims["exp"]),
            resource=self._settings.resource,
            subject=claims["sub"],
            claims={
                name: claims[name]
                for name in ("iss", "aud", "jti", "act", "cid", "single_use", "authorization_details")
                if name in claims
            },
        )

    def decode(self, token: str) -> dict:
        """The token's claims when it passes every check; raises otherwise."""
        if not token or len(token) > MAX_TOKEN_LENGTH:
            raise InvalidToken("empty or oversized")
        header = jwt.get_unverified_header(token)
        if header.get("alg") != "ES256":
            raise InvalidToken("not ES256")
        if str(header.get("typ", "")).lower() not in ACCESS_TOKEN_TYPES:
            raise InvalidToken("not an access token (typ)")
        kid = header.get("kid")
        if not isinstance(kid, str) or not kid:
            raise InvalidToken("no kid")
        key = self._keys.key(kid)
        if key is None:
            raise InvalidToken("unknown kid")
        claims = jwt.decode(
            token,
            key,
            algorithms=["ES256"],
            audience=self._settings.resource,
            issuer=self._settings.authorization_server,
            leeway=LEEWAY_SECONDS,
            options={"require": REQUIRED_CLAIMS},
        )
        for name in ("sub", "scope", "client_id", "jti"):
            if not isinstance(claims.get(name), str) or not claims[name]:
                raise InvalidToken(f"{name} is not text")
        act = claims.get("act")
        if act is not None and not (isinstance(act, dict) and isinstance(act.get("sub"), str) and act["sub"]):
            raise InvalidToken("act without sub")
        return claims


def person_and_actor(token: AccessToken) -> tuple[str | None, str | None]:
    """Who the token is for and who acts: (sub, act.sub). A program's own token (sub = client_id) has no
    person."""
    claims = token.claims or {}
    act = claims.get("act")
    actor = act.get("sub") if isinstance(act, dict) else None
    if token.subject is None or token.subject == token.client_id:
        return None, actor
    return token.subject, actor
