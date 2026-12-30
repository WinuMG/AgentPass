# User and admin guide

For the people who use AgentPass and for the admins who run the console. Technical set-up is in the
[deployment guide](deployment-guide.md).

## For everyone

**Create an account.** Open `/signup`, enter your email and a password of at least 12 characters, then log in. AgentPass
sends no emails, so nobody can reset a forgotten password by email: add a passkey early.

**Add a passkey.** Account > Passkeys > *Add a passkey*. Your phone or computer asks for your fingerprint, face or PIN.
From then on *Log in with a passkey* works without a password. You also need a passkey to approve payments. If AgentPass
asks you to log in again first, that is on purpose: a passkey can only be added within 10 minutes of a login.

**Turn on 2-step login.** Account > 2-step verification > *Turn on*. Scan the code with an authenticator app and type the
six digits. After that, a password login also asks for a code. There are no recovery codes: if you lose your phone, ask
an admin.

**Allow an app or an AI agent.** The first time, AgentPass shows exactly what it asks for. For an agent you also choose
how long (one hour is the default). Things marked *will ask you each time* are never allowed in advance.

![The consent page: MediBot asks to act for Kasun](images/consent.png)

**Approve something an agent wants to do.** Open Account > Approvals (or `/approve` on your phone). Read the amount and the
payee: this is exactly what you allow, once. *Approve with passkey*, or *Deny*. A request ends by itself after two minutes.
If you did not ask for it, deny it.

![Approving a payment on a phone](images/approve-phone.png)

**Take a permission back.** Account > Connected agents > *Revoke*. The agent gets no new tokens from that moment. A token it
already holds can keep working in some tools for up to five minutes; payments stop at once.

## For admins

The console is at `/console` on the same address as AgentPass. Admins need a **passkey or 2-step login**; a password alone is
not enough. Your technical team makes the first admin ([deployment guide](deployment-guide.md#the-first-admin)).

| Page | What you do there |
|---|---|
| **Users** | Find someone by email. *Disable* logs them out everywhere at once and can be undone. *Reset 2-step* helps someone who lost their phone: check who they are first. *Delete* is final: you type the email to confirm. Someone who owns AI agents cannot be deleted before those agents are. |
| **Apps** | Register an app that logs people in. Its secret is shown **once**: copy it then. *Rotate secret* makes a new one and the old one stops at once. *Self-registered* apps added themselves; delete the ones you do not know. |
| **Agents** | Register an AI agent: who owns it, what it may ever do, which of those are *risky* (the user approves each time), which API it is for, and the day its permission ends. *Suspend* stops it at once and asks for the reason. *Activate* lets it act again, but its users must log in to it again, and an approval that was waiting has to be asked for again. *Rotate secret* gives it a new secret and ends the old one. |
| **Consents** | Who allowed which agent to do what, until when. *Revoke* ends one. |
| **Audit log** | Everything that happened, newest first. Red rows were refused or blocked. *Details* shows who, which agent, and the request id your technical team can look up. |

![Users](images/console-users.png)

![Agents](images/console-agents.png)

![Audit log](images/console-audit.png)

![The details of one audit row](images/console-audit-details.png)

### When something looks wrong

| You see | What to do |
|---|---|
| Many *Login failed* rows for one person | Someone may be guessing. Disable the account if a login succeeded that the person does not recognise. |
| *Refresh token reused* (blocked) | A stolen token, or an app that asks twice. AgentPass already ended that login. If it repeats for one app, tell its makers. |
| *Tool call blocked* | An agent tried something it may not do. Open *Details* for the tool and the reason. If you do not trust it, suspend the agent. |
| *Too many sign-ups* | One address made too many accounts in an hour. In an office where many people share an address, the limit can be raised. |
| The secret of an app or agent may have leaked | *Rotate secret* (Apps > *Edit*, or Agents), and give it the new one. |
| A signing key may have leaked | Your technical team: README, "If the signing key leaks". |

Changing signing keys has no page in the console; it happens by itself every 30 days.
