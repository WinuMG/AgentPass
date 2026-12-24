# 10 — Deployment readiness

What was really started, stopped and restored, and what was not. How to do it: [deployment guide](../deployment-guide.md).

| Check | Status | Evidence |
|---|---|---|
| Images of the server, console, tool server and MediBot | VERIFIED PASS | Built from this code; no High or Critical hole that has a fix ([07](07-security-audit.md)) |
| Docker Compose from an empty database | FIXED AND VERIFIED | FA-02. With the images built: about 25 seconds to start, 8 to seed, 21 for MediBot |
| The normal set-up has no demo accounts or secrets | VERIFIED PASS | The `dev` profile is on only in `docker-compose.demo.yml` |
| Two server copies on one database and Redis | VERIFIED PASS | Six tests with parallel requests over both. A login on one copy continues on the other when the first one stops |
| New database, and an update from version 14 | VERIFIED PASS | The version before also still runs on the version 15 database, so going back needs no restore |
| Backup and restore | VERIFIED PASS | Restored into another database with an empty Redis: all 540 audit rows, the same keys, old passwords, 2-step login and tokens work |
| Stopping | VERIFIED PASS | Every container stops by itself in 0.7 to 1.3 seconds when idle |
| Restart after a failure | FIXED AND VERIFIED | FA-11. Redis back: works again in about 2 seconds. PostgreSQL back: about 13 |
| Redis with a password and TLS | FIXED AND VERIFIED | FA-12. With a wrong password the server does not start |
| Helm chart: written correctly | VERIFIED PASS | `helm lint` and `helm template`; it refuses to install without passwords, without https, or with the console on another host |
| **Helm chart on a real Kubernetes cluster** | **NOT TESTED** | Never installed on one in this audit. The rolling update and the memory setting (FA-21) are therefore not proven there either |
| CI on GitHub | NOT TESTED | The new jobs ran by hand, not on GitHub: nothing was pushed (FA-18) |
| A clone on another computer | NOT TESTED | Tested in a second folder on this computer |
| Metrics and alarms | VERIFIED PASS | The rules are valid (`promtool`). Sending an alarm to someone needs an Alertmanager |
| Production TLS, real domain | NOT TESTED | Needs the client's environment |

## Before going live

1. Install the chart on a test cluster with two copies, log in, and update it once while it is in use.
2. Let CI run on GitHub and turn green.
3. Give Redis a password, TLS and its append-only file; keep the master key somewhere safe and separate from the database backup.
4. Put a request limit at the ingress and close the metrics port with a NetworkPolicy.
