# 06 — PostgreSQL and Redis

**Result: FIXED AND VERIFIED.** Problems found: [FA-07](11-fixes-and-changelog.md#fa-07), [FA-08](11-fixes-and-changelog.md#fa-08),
[FA-11](11-fixes-and-changelog.md#fa-11), [FA-12](11-fixes-and-changelog.md#fa-12), [FA-13](11-fixes-and-changelog.md#fa-13). What each table
holds and which rules the database keeps by itself is in [Database schema](../database-schema.md).

## PostgreSQL

| Checked | Result | How |
|---|---|---|
| Migrations `V1` to `V15` on an empty database | VERIFIED PASS | Every Java test run and every fresh start of the containers |
| Upgrade of a database that is in use (`V14` → `V15`) | VERIFIED PASS | On a copy with data. `V15` only adds an empty column |
| Going back to the version before | VERIFIED PASS | The old server started on the new schema; logins and tokens worked |
| Backup and restore | VERIFIED PASS | Restored into an empty database: the audit rows were identical byte for byte, the lock on the audit log was still there, old passwords, 2-step secrets and tokens worked |
| Code and tables fit | VERIFIED PASS | Hibernate compares them at every start and refuses to run otherwise |
| Rules in the database, not only in the code | VERIFIED PASS | Unique emails whatever the case, one active signing key, one open consent, risky scopes a part of the allowed ones, an end date for every agent |
| Nothing left without its owner | VERIFIED PASS | Foreign keys on every link; the audit log has none, so that history survives a deletion |
| Audit log cannot be changed | VERIFIED PASS | A trigger refuses `UPDATE`, `DELETE` and `TRUNCATE` |
| SQL injection | VERIFIED PASS | Every value is a parameter; the few dynamic filters add fixed text only |
| Times | VERIFIED PASS | `timestamptz` everywhere, UTC in the code |
| Connections | VERIFIED PASS | At most 20 per copy, 3 seconds to get one, always given back |
| Queries per page | VERIFIED PASS | No list runs one query per row |

**Indexes.** The earlier review measured the lookups that had no index, on 500,000 tokens, and added `V14`: a user's live tokens went from
40 ms to 0.7 ms, and deleting 1,000 old tokens from 43 seconds to 0.03. Nothing was added in this audit: no slow query was found, and
`correlation_id` has no index on purpose, because it is only ever used by hand after an incident.

**The audit log grows for ever.** That is its job. At a few million rows its page will become slow, because it counts all matches. What to
keep, and for how long, is a decision for the client ([known limitations](../known-limitations.md)).

## Redis

Everything in Redis goes away by itself. Names that could tell something (emails, tickets, codes) are stored as a hash.

| What | Lives for | Used once by |
|---|---|---|
| Browser session | 30 minutes without a click | |
| Login code | 60 seconds | `GETDEL` |
| "This code was used" and "this token was used or revoked" | As long as the token could live | `SET NX` |
| Approval request | 2 minutes | One Lua script for each step |
| Passkey challenge | 5 minutes | `GETDEL` |
| "This consent page was answered" | 1 hour | `SET NX` |
| Passkey confirmation of an approval | 5 minutes | `SET NX` |
| Failed logins, wrong app secrets | 15 minutes | Counted in one step with the lifetime |
| Sign-ups, self-registrations | 1 hour | the same |
| "This consent is open" | 30 seconds | Dropped at once when it is revoked |

| Checked | Result | How |
|---|---|---|
| Every key has a lifetime | VERIFIED PASS | All 116 keys of the running system listed after the browser tests: none without one |
| Two features never use the same name | VERIFIED PASS | Each has its own prefix |
| Redis stopped while in use | FIXED AND VERIFIED | `503` within 4 seconds, nothing allowed; works again about 2 seconds after Redis is back ([FA-11](11-fixes-and-changelog.md#fa-11)) |
| Redis full | FIXED AND VERIFIED after the audit | Nothing is allowed, and it works again by itself. The answer was `500`, now it is `503` ([FA-38](11-fixes-and-changelog.md#fa-38)) |
| Redis empty after a restart | VERIFIED PASS | People log in again. Revoked consents stay revoked, because PostgreSQL knows them. An access token revoked in the last minutes would work until it expires |
| Password and encryption | FIXED AND VERIFIED | [FA-12](11-fixes-and-changelog.md#fa-12) |
| Several copies of the server | VERIFIED PASS | Nothing depends on one copy's memory: all tests of the next section ran against two copies |

**One setting matters: `maxmemory-policy noeviction`.** It is Redis's own default, but some hosted services use another one. With
another policy a full Redis drops keys to make room, and "this token is revoked" could be one of them. The
[deployment guide](../deployment-guide.md#backup-and-restore) says so.

## Two requests at once

What may happen only once, tried with many requests at the same moment. "Two copies" means spread over two running servers.

| What | Kept by | Test |
|---|---|---|
| A login code gives tokens once | Redis `GETDEL` | `test_a_login_code_gives_tokens_once` (two copies) |
| A refresh token is exchanged at most once | Row lock | `test_a_refresh_token_is_exchanged_at_most_once` (two copies) |
| One approval: one decision, one token, one payment | Lua scripts, `SET NX` | `test_one_approval_one_decision_one_token_one_payment` (two copies) |
| A revoked agent is refused everywhere at once | Mark in Redis, then PostgreSQL | `test_a_revoked_agent_is_refused_by_every_copy_at_once` (two copies) |
| Key changes leave exactly one active key | Row lock, unique index | `test_parallel_key_changes_leave_one_signing_key_and_good_tokens` (two copies) |
| A 2-step code lets one login in | Row lock | `TotpFlowTest.twoParallelLoginsWithOneCodeLetOnlyOneIn` |
| Two admins cannot remove each other | Row locks, always in the same order | `AdminApiTest.twoAdminsRemovingEachOtherAtOnceLeaveOneAdmin` |
| One device becomes one passkey | Unique index | `PasskeyFlowTest.theSameDeviceRegisteredTwiceAtOnceIsAddedOnceAndTheOtherIsToldSo` |
| One order for one `Idempotency-Key` | Lock in the tool server | `tests/e2e/test_parallel_requests.py` |

**Isolation.** PostgreSQL's normal level (read committed) is enough, because each of these takes a lock or runs into a unique index.
