# ADR 0005: CIBA in poll mode only

- Status: Accepted
- Date: 2026-12-03

## Context

For risky actions (paying, for example) an agent must get the user's own approval on their phone: OpenID Connect
Client-Initiated Backchannel Authentication (CIBA). The agent calls `/bc-authorize` and gets an `auth_req_id`; the
user approves or denies on `/approve` with a passkey. CIBA offers three ways for the agent to learn the result:

- **poll**: the agent asks `/token` again every few seconds;
- **ping**: AgentPass calls the agent's callback URL to say "ready", then the agent collects the token at `/token`;
- **push**: AgentPass sends the token itself to the agent's callback URL.

## Decision

Support **poll mode only**. Discovery says `backchannel_token_delivery_modes_supported: ["poll"]`. The agent polls
`/token` with `grant_type=urn:openid:params:grant-type:ciba` every `interval` seconds (5 by default,
`agentpass.ciba-poll-interval`): `authorization_pending` while waiting, `slow_down` (and 5 seconds more) when it asks
too soon, `access_denied` or `expired_token` at the end, or the token once approved. A phone notification (ntfy) is
optional and never carries the request's details.

## Why

- **No calls from AgentPass into agents.** Ping and push need a callback URL on every agent, reachable from
  AgentPass. That means outgoing requests to addresses chosen by clients (a server-side request forgery risk), TLS
  and authentication for every callback, and retries when an agent is down. Poll needs none of it: the agent only
  ever calls AgentPass, with its own client credentials.
- **Push would put a token in an outgoing request.** With poll the token only ever leaves in the answer to the agent's
  own authenticated request.
- Agents such as MediBot run behind NAT or on a laptop and often have no public URL at all.
- The cost is small: an approval takes a person several seconds anyway, and a poll every 5 seconds is one cheap
  Redis read (ADR 0004).

## Consequences

- Up to one interval (5 s) between the user's tap and the agent noticing; acceptable for a person approving a
  payment.
- Polling load grows with open requests; `slow_down` and the 2-minute ticket lifetime bound it, and each request
  belongs to one client (another client's ticket gets `invalid_grant`).
- Ping or push can be added later behind the same tickets if an agent needs instant results; callback URLs would then
  have to be registered per client and checked like redirect URIs.
