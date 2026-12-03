"""The session store under a flood: anyone can start a login (GET /login makes a session), so sessions that never
logged in must never push out people who did. Otherwise a script calling /login in a loop logs everybody out."""

from __future__ import annotations

import time

from oauth import Login, PendingLogin, PendingLogins
from sessions import ANONYMOUS_IDLE_SECONDS, IDLE_SECONDS, SessionStore


class Clock:
    def __init__(self) -> None:
        self.now = 1000.0

    def __call__(self) -> float:
        return self.now


def logged_in(store: SessionStore, name: str):
    return store.start_login(None, Login(name, f"{name}@example.com", "token", time.time() + 900))


def test_a_flood_of_anonymous_sessions_never_pushes_out_a_logged_in_one():
    store = SessionStore(max_sessions=50, max_anonymous=10)
    people = [logged_in(store, f"user-{n}") for n in range(5)]

    for _ in range(1000):
        store.create()

    assert all(store.get(person.id) is person for person in people)


def test_anonymous_sessions_are_capped_oldest_first():
    clock = Clock()
    store = SessionStore(max_sessions=50, max_anonymous=3, clock=clock)
    sessions = []
    for _ in range(5):
        clock.now += 1
        sessions.append(store.create())

    assert [store.get(s.id) is not None for s in sessions] == [False, False, True, True, True]


def test_an_idle_anonymous_session_ends_sooner_than_a_logged_in_one():
    clock = Clock()
    store = SessionStore(clock=clock)
    anonymous = store.create()
    person = logged_in(store, "kasun")

    clock.now += ANONYMOUS_IDLE_SECONDS + 1

    assert store.get(anonymous.id) is None
    assert store.get(person.id) is person
    assert ANONYMOUS_IDLE_SECONDS < IDLE_SECONDS


def test_when_the_store_is_full_of_logged_in_people_the_least_recent_goes():
    clock = Clock()
    store = SessionStore(max_sessions=3, max_anonymous=3, clock=clock)
    people = []
    for n in range(3):
        clock.now += 1
        people.append(logged_in(store, f"user-{n}"))
    clock.now += 1
    store.get(people[0].id)  # user-0 is active again

    clock.now += 1
    newcomer = logged_in(store, "user-3")

    assert store.get(people[1].id) is None  # the least recently seen
    assert store.get(people[0].id) is people[0]
    assert store.get(newcomer.id) is newcomer


def test_pending_logins_are_capped_oldest_first():
    pending = PendingLogins(max_entries=3)
    for n in range(5):
        pending.put(f"state-{n}", PendingLogin("verifier", "nonce", time.monotonic() + n))

    assert pending.take("state-0") is None
    assert pending.take("state-1") is None
    assert pending.take("state-4") is not None
