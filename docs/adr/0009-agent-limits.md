# ADR 0009: A limit on how often an agent may use the tools

- Status: Accepted
- Date: 2026-12-30

## Context

An agent that goes wrong does it fast: a loop can ask for hundreds of appointments in a minute, each one with a good
token. The person sees it too late, and the administrator cannot press *Suspend* before it has happened.

## Decision

AgentPass counts the calls of each agent and stops it for the rest of the minute when it passes its limit.

- **Where:** in the check before every tool (ADR 0007), after the token and before everything else. The tool server gets
  429 with `Retry-After` and does nothing.
- **What counts:** every try with a good token, also one that is refused afterwards. An agent that keeps asking for
  forbidden things is stopped too.
- **How:** one counter per agent in Redis, raised by one atomic step, so all copies of AgentPass count together. The
  minute starts with the first call.
- **How many:** 60 a minute (`AGENTPASS_AGENT_CALLS_PER_MINUTE`), until an administrator chooses another limit, or none,
  on the agent's page (table `agent_quotas`). A change counts for the next call.
- **The audit log** gets one row for the first call over the limit in each minute (`agent.limit_reached`), not one for
  every call.
- **Tokens that are already dead** do not count for the agent. Somebody with an old, stolen token could otherwise stop
  the real agent. They have a counter of their own, which only decides that at most 10 refusals per agent and minute are
  written down.

## Why

- **Before the approval is used up.** The person's yes to a payment is still good when the agent comes back a minute
  later.
- **Counting first, then comparing.** Eleven calls at the same moment get eleven different numbers, so no more than ten
  can pass. Asking first and counting later would let all of them through.
- **A fixed minute instead of a sliding one.** One number per agent is easy to explain and to show on the page.

## Consequences

- Around the change of a minute an agent can make up to twice its limit in a short time.
- Without Redis nothing can be counted, so no tool acts. This was already so for approvals.
- A limit is per agent, for all its users together. One busy user can use it up for the others.
