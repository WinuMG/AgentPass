"""Small tokens for each tool (Day 45): MediBot never sends Kasun's own login token to the tools.

- get_agent_token(): MediBot's own token (client_credentials), the "actor" in every exchange. Kept until a minute
  before it expires. Its audience is MediBot itself, so it opens no tool on its own.
- get_delegated_token(session, scope): RFC 8693 Token Exchange. subject_token = Kasun's login token,
  actor_token = MediBot's token, one scope, and the tools' resource. The answer is a token for the tools only
  ("aud"), with only that scope, that says both who (Kasun, "sub") and who acts (MediBot, "act"). One per scope
  per session, kept until a minute before it expires.

AgentPass refuses, never trims: a scope Kasun did not allow is an error (`invalid_scope`), not a smaller token.
`invalid_grant` means the login or the consent is over (expired, revoked in AgentPass, the agent suspended):
Kasun has to log in again.
"""

from __future__ import annotations

import asyncio
import time

from oauth import ACCESS_TOKEN_TYPE, TOKEN_EXCHANGE_GRANT, AgentPass, AgentPassError
from sessions import CachedToken, Session

EARLY_SECONDS = 60


class LoginRequired(Exception):
    """Kasun must log in again (the login token expired, or the consent ended)."""


class TokenError(Exception):
    """A token could not be had; the message is safe to show to the person and the AI."""


class Tokens:
    def __init__(self, agentpass: AgentPass) -> None:
        self.agentpass = agentpass
        self._agent: CachedToken | None = None
        self._agent_lock = asyncio.Lock()

    async def get_agent_token(self) -> str:
        async with self._agent_lock:
            if self._agent is None or not _fresh(self._agent):
                provider = await self.agentpass.metadata()
                try:
                    body = await self.agentpass.post_form(provider.token_endpoint, {"grant_type": "client_credentials"})
                except AgentPassError as error:
                    raise TokenError(f"MediBot could not get its own token ({error.error})") from error
                self._agent = _cached(body, None)
            return self._agent.value

    def forget_agent_token(self) -> None:
        self._agent = None

    async def get_delegated_token(self, session: Session, scope: str) -> str:
        if not session.logged_in() or session.login is None:
            raise LoginRequired()
        cached = session.delegated.get(scope)
        if cached is not None and _fresh(cached):
            return cached.value
        try:
            body = await self._exchange(session, scope)
        except AgentPassError as error:
            if error.error != "invalid_grant":
                raise _token_error(error, scope) from error
            # Our own token may be the stale one (e.g. AgentPass restarted): get a new one and try once more.
            self.forget_agent_token()
            try:
                body = await self._exchange(session, scope)
            except AgentPassError as again:
                if again.error == "invalid_grant":
                    session.delegated.clear()
                    raise LoginRequired() from again
                raise _token_error(again, scope) from again
        token = _cached(body, session.login.expires_at)
        session.delegated[scope] = token
        return token.value

    def forget(self, session: Session, scope: str) -> None:
        session.delegated.pop(scope, None)

    async def _exchange(self, session: Session, scope: str) -> dict:
        if session.login is None:
            raise LoginRequired()
        provider = await self.agentpass.metadata()
        return await self.agentpass.post_form(
            provider.token_endpoint,
            {
                "grant_type": TOKEN_EXCHANGE_GRANT,
                "subject_token": session.login.access_token,
                "subject_token_type": ACCESS_TOKEN_TYPE,
                "actor_token": await self.get_agent_token(),
                "actor_token_type": ACCESS_TOKEN_TYPE,
                "scope": scope,
                "resource": self.agentpass.settings.resource,
            },
        )


def _fresh(token: CachedToken) -> bool:
    return token.expires_at - EARLY_SECONDS > time.time()


def _cached(body: dict, not_after: float | None) -> CachedToken:
    value = body.get("access_token")
    expires_in = body.get("expires_in")
    if not isinstance(value, str) or not isinstance(expires_in, int) or expires_in <= 0:
        raise TokenError("AgentPass answered without a usable token")
    expires_at = time.time() + expires_in
    if not_after is not None:
        expires_at = min(expires_at, not_after)
    return CachedToken(value, expires_at)


def _token_error(error: AgentPassError, scope: str) -> TokenError:
    if error.error == "invalid_scope":
        return TokenError(f"The person has not allowed MediBot to use {scope}")
    if error.error == "invalid_client":
        return TokenError("AgentPass does not accept MediBot's credentials (check the agent and its secret)")
    if error.error == "unreachable":
        return TokenError("AgentPass could not be reached; try again in a moment")
    return TokenError(f"AgentPass refused a token for {scope} ({error.error})")
