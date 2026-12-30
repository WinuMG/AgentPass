# ADR 0007: Ask AgentPass right before every tool acts

- Status: Accepted
- Date: 2026-12-30

## Context

In version 1.0 the tool server checked tokens by their signature (ADR 0002). Only `pay` asked AgentPass, through
`/introspect`. So a suspended agent, or one whose user had just ended the consent, could still book, order and read for
up to 5 minutes, until its token expired. An administrator could decide what an agent may do only when registering it.

## Decision

Every tool asks AgentPass once, after all its own checks and right before it acts:

```
POST /internal/api/tool-authorizations        (HTTP Basic, trusted APIs only)
{"token": "...", "action": "pay", "operation": {"type": "payment", "order_id": "ord-1", "amount": 1450, ...}}

{"decision": "allowed", "reasonCode": "approved", "jti": "...", "correlationId": "..."}
```

| Status | Meaning |
|---|---|
| 200 | A decision: `allowed`, `denied` or `approval_required` |
| 400, 401, 403 | A bad question, an unknown caller, or a caller that is not a trusted API |
| 429 with `Retry-After` | The agent is over its limit |
| 503 with `Retry-After` | PostgreSQL or Redis does not answer |

AgentPass checks in this order: the token is good at this moment (signature, not cancelled, consent, person, agent);
it is for the API that asks; the token has the tool's scope; no policy forbids it; when a risky scope or a policy asks
for one, there is a person's approval; the approval is for exactly this operation; the approval is now used up; the audit
row is saved. Only then does it answer.

- **No answer means nothing happens.** This includes `search_doctors`, which worked without AgentPass before.
- **AgentPass knows the tools**: `agentpass.resources[].actions` lists each tool and its scope. An unknown tool is refused.
- **The tool server says what it will do** (`operation`) from its own data: the saved order, never the words of the AI.
- **A payment always needs an approval**, also for an agent that was registered in version 1.0 without that rule.
- **The answer names the token** (`jti`), so an answer about another token is never taken for a yes.
- **The answer counts for this one call.** It is never stored, and there is no permit to show later: nothing would check
  it.
- **AgentPass writes the audit row** for what it decided. The tool server reports only the calls it blocked by itself.
- **The caller learns only `token_inactive`** about a dead token. The audit log says why.

`/introspect` keeps working as before for other callers. The tool server no longer uses it, and `INTROSPECT_TOOLS` is
gone: every tool now does what only listed tools did.

### Second part: policies

An administrator can set rules for one agent, several or all of them (tables `policies` and `agent_policies`, *Policies*
in the console). There are three kinds, each one small class behind the interface `policy.PolicyRule`:

| Type | Example | Result |
|---|---|---|
| `SCOPE_RESTRICTION` | This agent may not use `medicine:order` | Denied |
| `TIME_WINDOW` | Bookings only 08:00 to 18:00, Asia/Colombo | Denied outside the hours |
| `ACTION_APPROVAL` | A person approves every `book_appointment` | Approval required |

- **Deny wins over approval, and approval wins over allow.** The order of the policies does not matter. So a booking
  outside the hours is refused also with an approval, and that approval is not used up.
- **A policy only makes things stricter.** It never gives a permission, never replaces the user's consent, and never
  removes the approval for a payment.
- **A policy that cannot be read denies everything** for its agents. Nobody knows what it was meant to stop.
- **The hours are about the call, not the appointment.** The start counts, the end does not, and a window may pass
  midnight. The time comes from AgentPass's own clock.
- **No cache.** Policies are read from PostgreSQL for every call, so a change counts for the next one.
- **The approval shows the exact booking.** The tool server answers `approval_required` with the `operation` it would do.
  The agent asks for exactly that (`authorization_details` of type `appointment`), AgentPass writes the sentence the
  person reads, and the tool acts only when doctor and time are the same. That is why `ACTION_APPROVAL` knows only
  `book_appointment` for now: a person must see what they approve.
- **Deleting retires.** The row stays, because the audit log names it. Each change writes what the policy said before
  and after. Saving over a newer change of somebody else is refused (409).
- **Policies are for agents.** A person's own token, or one of another app, has none.

## Why

- **One call instead of three.** `pay` asked `/introspect` and then reported to `/audit/events`; other tools reported.
  Now each tool makes one call that does both, and the row and the decision cannot disagree.
- **Not `/introspect` with more fields.** It answers "is this token good?" (RFC 7662). "May this tool do this now?" is
  another question, with other input and three answers.
- **Not a rule engine such as OPA.** Three kinds of rule cover what an administrator asks for today, all about data
  AgentPass already has, and a form can explain them. A fourth kind is one more class.
- **No limit on amounts.** Every payment needs the person's approval, who sees the amount, so it would change nothing.

## Consequences

- AgentPass is now on the path of every tool call, which ADR 0002 avoided. If it is down, no tool works. For tools that
  book, order, pay and open medical records, stopping is better than guessing.
- Each tool call costs one request more than a signature check. `tests/k6/tool-authorization.js` measures it.
- If the answer is lost after the approval was used up, the person must approve again. The tool server never asks twice
  for one call, so an approval is never used for two actions.
- An API that checks tokens by their signature only is unchanged: ADR 0002 still describes what it can and cannot see.
