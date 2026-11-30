"""Server-side sessions: the browser only holds a random id (cookie), everything else stays here.

Kasun's tokens are never sent to the browser and never given to the AI. A session holds:
- who logged in and the login (subject) token,
- the small delegated tokens, one per scope, until shortly before they expire,
- the orders the tool server created in this chat (so a payment's amount and payee come from the server's
  answer, never from the AI's words),
- a CSRF token for the page's POST requests, and a lock so one chat runs at a time.

Sessions live in memory: a restart logs everyone out, which is fine for the demo. The id is replaced at login
(no session fixation), idle sessions end after IDLE_SECONDS, every session after MAX_AGE_SECONDS, and at most
MAX_SESSIONS exist (the oldest go first).
"""

from __future__ import annotations

import asyncio
import secrets
import threading
import time
from dataclasses import dataclass, field

from oauth import Login

IDLE_SECONDS = 30 * 60
MAX_AGE_SECONDS = 8 * 60 * 60
MAX_SESSIONS = 5000


@dataclass(frozen=True)
class CachedToken:
    value: str
    expires_at: float


@dataclass(frozen=True)
class OrderRecord:
    """An order exactly as the tool server answered it."""

    order_id: str
    total_lkr: int
    payee: str


@dataclass
class Session:
    id: str
    csrf: str = field(default_factory=lambda: secrets.token_urlsafe(32))
    created: float = field(default_factory=time.monotonic)
    last_seen: float = field(default_factory=time.monotonic)
    oauth_state: str | None = None
    login: Login | None = None
    thread_id: str = field(default_factory=lambda: secrets.token_urlsafe(16))
    delegated: dict[str, CachedToken] = field(default_factory=dict)
    orders: dict[str, OrderRecord] = field(default_factory=dict)
    busy: asyncio.Lock = field(default_factory=asyncio.Lock)

    def logged_in(self, now: float | None = None) -> bool:
        """True while the login token is still good (it cannot be refreshed: agents get no refresh token)."""
        return self.login is not None and self.login.expires_at > (now or time.time())


class SessionStore:
    def __init__(self, idle_seconds: float = IDLE_SECONDS, max_age_seconds: float = MAX_AGE_SECONDS) -> None:
        self._idle = idle_seconds
        self._max_age = max_age_seconds
        self._sessions: dict[str, Session] = {}
        self._lock = threading.Lock()

    def create(self) -> Session:
        session = Session(id=secrets.token_urlsafe(32))
        with self._lock:
            self._clean(time.monotonic())
            while len(self._sessions) >= MAX_SESSIONS:
                oldest = min(self._sessions.values(), key=lambda s: s.last_seen)
                del self._sessions[oldest.id]
            self._sessions[session.id] = session
        return session

    def get(self, session_id: str | None) -> Session | None:
        if not session_id:
            return None
        now = time.monotonic()
        with self._lock:
            session = self._sessions.get(session_id)
            if session is None:
                return None
            if self._expired(session, now):
                del self._sessions[session_id]
                return None
            session.last_seen = now
            return session

    def start_login(self, old: Session | None, login: Login) -> Session:
        """A fresh session (new id, new CSRF token, new chat) for a person who just logged in. The old one ends.

        Logging in again as the same person (the login token lasts 15 minutes) keeps the chat and the orders."""
        new = self.create()
        new.login = login
        if old is not None:
            if old.login is not None and old.login.sub == login.sub:
                new.thread_id = old.thread_id
                new.orders = dict(old.orders)
            self.delete(old.id)
        return new

    def delete(self, session_id: str) -> None:
        with self._lock:
            self._sessions.pop(session_id, None)

    def _expired(self, session: Session, now: float) -> bool:
        return now - session.last_seen >= self._idle or now - session.created >= self._max_age

    def _clean(self, now: float) -> None:
        for session_id in [s.id for s in self._sessions.values() if self._expired(s, now)]:
            del self._sessions[session_id]
