# Demo issues (Days 48–49)

Day 48 asks for each problem found while rehearsing the demo to be written down, and Day 49 for them to be fixed,
most important first. These were found on 3 Dec 2026 by:

- a dry run of the whole story against real services: AgentPass, the tool server and the MediBot web app, with a
  scripted stand-in for the AI and the `e2e` profile in place of the phone;
- a check of the documentation's demo script (Section 8.2) against the code.

Kept here instead of as GitHub issues (the user's choice). Copy any open one to GitHub with the label `demo` if it
should be tracked there.

| # | Severity | Problem | Status |
|---|---|---|---|
| 1 | High | **The demo script did not match the demo data.** It books Dr. Perera "for Friday" (his slots are Monday and Wednesday) and shows "Approve LKR 2,500 to City Pharmacy?" (the payee is `medibot-pharmacy`, and no medicine order adds up to 2,500). | Fixed: [README.md](README.md) is a runbook with the real words and values ("Book Dr. Perera for Monday at 9", "Pay LKR 1,450 to medibot-pharmacy"). |
| 2 | High | **No way to start the demo the same way twice.** Each start needed SQL for the admin, the agent registered by hand in the console, its secret copied into `medibot/agent/.env`, and both patients' account ids typed into `PATIENT_LINKS`. | Fixed: `scripts/seed_demo.py` does all of it through AgentPass's APIs (SQL only for the admin flag) and writes both settings files. It can be run again safely. |
| 3 | High | **The documented reset starts only Postgres and Redis**, and the `medibot-mcp` client exists only with the `dev` profile. Without it the tool server cannot confirm payments (`pay` fails) or report blocked calls (no red row). | Fixed: the seed script checks for the client first and stops with "start it with the dev profile". The runbook starts AgentPass with `dev`. |
| 4 | High | **No automated proof of the whole story.** A broken step was found only by clicking through it. | Fixed: `tests/e2e` (Day 47) runs login, consent, booking, ordering, the approval, payment, the trick and the audit check; it passed 3 times in a row against the dry-run set-up. |
| 5 | Medium | **Opening MediBot at `http://127.0.0.1:3001`** (the address uvicorn prints) breaks the login: AgentPass sends it back to `localhost:3001`, where the browser has no session, so it says "This login answer does not belong to a login started here". | Fixed: MediBot's pages first move the browser to the redirect URI's host name (`medibot/agent/web.py`, with a test). |
| 6 | Medium | **A blocked call is not reported** when the tool server runs without `CLIENT_SECRET`: the 403 still happens, but no red row appears. | Fixed for the demo: `scripts/demo-env.ps1` sets it, and the runbook starts the tool server from it. The e2e test fails if the red row is missing. |
| 7 | Medium | **A second rehearsal finds Dr. Perera's Monday slots already booked**: bookings and orders live in the tool server's memory. | Runbook: restart the tool server before each run (step 4), or book Dr. Jayasinghe. The e2e test books the first free slot, so it can run any number of times. |
| 8 | Medium | **The AI may refuse the trick by itself** (its prompt says to ask only for the patient's own record), and then there is no 403 and no red row to show. | Runbook fallback: say it is the first line of defence, then show the second (the e2e test, or the red row from the rehearsal). Not changed in code: the prompt is a real defence. |
| 9 | Medium | **Kasun's passkey cannot be scripted**, and a phone needs HTTPS for passkeys. | User step: runbook steps 2 and 7 (tunnel, add the passkey on the phone before the demo). |
| 10 | Low | **Registering MediBot live in the console** (0:20–0:50) takes longer than 30 seconds, and the new secret has to be copied into MediBot's `.env` and MediBot restarted. | Changed: the seed script registers it, and the demo opens it in the console to show its limits (scopes, the risky scope, the end date). |
| 11 | Low | The README's example approval message said `Pay LKR 2,500 to medibot-pharmacy`. | Fixed: LKR 1,450, as in the demo. |
| 12 | Low | The e2e test logs the admin in with a 2-step code. A code can be used once, so a second run within the same 30 seconds waits for the next code (the run takes about 30 s instead of 5). | Accepted: correct behaviour of 2-step login. |

## Still to do by the user (Milestone 4)

- Three timed rehearsals with the real AI (an Anthropic key) and the phone, each under 3 minutes, logged in the
  table at the end of [README.md](README.md). Add anything new to the table above.
