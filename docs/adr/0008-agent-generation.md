# ADR 0008: A generation number that ends everything an agent held

- Status: Accepted
- Date: 2026-12-30

## Context

An administrator suspends an agent because something is wrong with it: its secret leaked, or it does things nobody asked
for. In version 1.0 its tokens were refused only while it was suspended. After *Activate*, a token or an approval from
before worked again until it expired, so a thief only had to wait.

## Decision

Every agent has a number, `agents.auth_generation`, starting at 1.

- Every token made for the agent carries it (claim `gen`): the person's login at the agent, the agent's own token, each
  delegated token and each one-time token. Every waiting approval holds it too.
- **Suspending adds 1.** AgentPass refuses any token or approval with another number, also after the agent is active
  again. `AccessTokenVerifier` compares it, so this holds for the check before every tool, `/introspect`, `/userinfo`
  and token exchange.
- The number put into a token comes from the same read of the agent that decided that it may act. A token signed while
  *Suspend* is pressed therefore carries the old number and never comes alive.
- Suspending needs a reason, which is kept in the audit log. The agent's row is locked, so pressing twice, or two
  administrators at once, count once.
- A token without the number is refused. Those are from version 1.0; the agent fetches new ones.

## Why

- **One number instead of a list of tokens.** AgentPass does not keep the tokens it signs. Collecting their ids to put
  them on the deny-list would miss the one being signed at that moment.
- **Not "tokens issued before 10:42".** Clocks of several copies differ, and a token from the same second would be
  unclear.

## Consequences

- **The users of the agent log in to it again** after a suspension: their login token belongs to the agent and is dead
  too. What they allowed the agent stays allowed, so they are not asked again. MediBot sends them to the login by itself.
- An API that checks only the signature still accepts an old token until it expires, at most 5 minutes for a delegated
  one. The MediBot tools ask AgentPass every time (ADR 0007).
- A tool that got its yes just before *Suspend* finishes what it was doing.
- After the update from version 1.0 every agent's tokens stop, and its users log in to it once.
