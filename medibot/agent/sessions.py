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

Anyone can start a login (GET /login makes a session), so sessions that never logged in are kept apart: at most
MAX_ANONYMOUS of them, ending after ANONYMOUS_IDLE_SECONDS, and they are always the first to go. A flood of
/login calls can therefore never push out people who are logged in; only real load (a store full of logged-in
people) evicts one, the least recently seen.
"""

from __future__ import annotations

import asyncio
import secrets
import threading
import time
from collections.abc import Callable
from dataclasses import dataclass, field

from oauth import Login

IDLE_SECONDS = 30 * 60
MAX_AGE_SECONDS = 8 * 60 * 60
MAX_SESSIONS = 5000
MAX_ANONYMOUS = 1000
ANONYMOUS_IDLE_SECONDS = 10 * 60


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
    def __init__(
        self,
        idle_seconds: float = IDLE_SECONDS,
        max_age_seconds: float = MAX_AGE_SECONDS,
        max_sessions: int = MAX_SESSIONS,
        max_anonymous: int = MAX_ANONYMOUS,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self._idle = idle_seconds
        self._max_age = max_age_seconds
        self._max_sessions = max_sessions
        self._max_anonymous = max_anonymous
        self._clock = clock
        self._sessions: dict[str, Session] = {}
        self._lock = threading.Lock()

    def create(self) -> Session:
        now = self._clock()
        session = Session(id=secrets.token_urlsafe(32), created=now, last_seen=now)
        with self._lock:
            self._clean(now)
            anonymous = [s for s in self._sessions.values() if s.login is None]
            # Sessions that never logged in go first, oldest first, and never take a logged-in person's place.
            anonymous.sort(key=lambda s: s.last_seen)
            while anonymous and (len(anonymous) >= self._max_anonymous or len(self._sessions) >= self._max_sessions):
                del self._sessions[anonymous.pop(0).id]
            while len(self._sessions) >= self._max_sessions:
                oldest = min(self._sessions.values(), key=lambda s: s.last_seen)
                del self._sessions[oldest.id]
            self._sessions[session.id] = session
        return session

    def get(self, session_id: str | None) -> Session | None:
        if not session_id:
            return None
        now = self._clock()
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
        idle = self._idle if session.login is not None else min(self._idle, ANONYMOUS_IDLE_SECONDS)
        return now - session.last_seen >= idle or now - session.created >= self._max_age

    def _clean(self, now: float) -> None:
        for session_id in [s.id for s in self._sessions.values() if self._expired(s, now)]:
            del self._sessions[session_id]
