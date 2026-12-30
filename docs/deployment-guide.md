# Deployment, configuration and recovery

For the people who run AgentPass. Version 1.0 is delivered with Docker
Compose, for one computer. A Helm chart for Kubernetes is included too, but it was never tried on a real cluster.

## What you need

- PostgreSQL 16 and Redis 7. Both must answer: without either, AgentPass refuses logins and tokens instead of guessing.
- One public **https** address for AgentPass, and the console under `/console` on the same address.
- A **master key**: `openssl rand -base64 32`. It encrypts the signing keys and 2-step secrets in the database.

> **Keep the master key safe, and apart from the database backup.** Without it a backup cannot be used: every signing key
> and every 2-step login would have to be made again. Whoever has both the key and a backup can sign tokens.

## On one computer (Docker Compose)

```bash
cp deploy/.env.example deploy/.env        # then put the master key in it
docker compose -f deploy/docker-compose.yml --profile app up -d --build --wait
```

AgentPass answers on http://localhost:8080 and the console on http://localhost:5173/console, on this computer only. This
set-up uses plain http and a public database password: it is for development and demos, not for the internet.

## On Kubernetes (Helm)

1. Build and push the two images: `server/` as `agentpass`, `console/` as `agentpass-console`.
2. Put the secrets in a file that is never committed, or make the Secret yourself and set `secrets.existingSecret`:

   ```yaml
   # secrets.yaml
   secrets:
     dbPassword: "..."
     masterKey: "..."          # the same on every upgrade
     redisPassword: "..."
   ```

3. Your own settings:

   ```yaml
   # values-prod.yaml
   image: { repository: registry.example.com/agentpass, tag: "1.0.0" }
   console:
     image: { repository: registry.example.com/agentpass-console, tag: "1.0.0" }
   config:
     issuer: https://id.example.com
     dbUrl: jdbc:postgresql://postgres.example.internal:5432/agentpass?sslmode=require
     redisHost: redis.example.internal
     redisSsl: "true"
     trustedProxies: "10.0.0.0/16"     # the ingress controller's addresses, see below
     mcpClientId: medibot-mcp
   ingress:
     enabled: true
     className: nginx
     tlsSecret: agentpass-tls
   ```

4. `helm upgrade --install agentpass deploy/helm/agentpass -f values-prod.yaml -f secrets.yaml`

The chart refuses to install without the secrets, with an `http://` issuer, or with a console on another host. The database
schema is created and updated when the server starts; several copies starting together wait for each other.

### Two settings that are easy to get wrong

- **`trustedProxies`.** Empty means every visitor looks like the ingress: one person's failed logins then block everybody,
  and the audit log shows the wrong address. Too wide a range lets people invent their address. List exactly the ingress.
- **`issuer`.** It is written into every token. Changing it later ends every token and breaks every app and passkey.

### The first admin

There is no sign-up for admins. Create a normal account, then once, in the database:

```sql
INSERT INTO user_roles (user_id, role) SELECT id, 'ADMIN' FROM users WHERE email = 'you@example.com';
```

Then add a passkey or 2-step login to that account; the console asks for it. Make a second admin on the **Users**
page of the console, so losing one phone locks nobody out. Developers and auditors get their role there too.

## Settings

| Variable | Default | Meaning |
|---|---|---|
| `AGENTPASS_ISSUER` | `http://localhost:8080` | The public address. https, except on localhost |
| `AGENTPASS_MASTER_KEY` | none, required | Base64 of 32 random bytes |
| `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | local values | PostgreSQL |
| `DB_POOL_SIZE` | `20` | Database connections per copy |
| `REDIS_HOST`, `REDIS_PORT` | `localhost`, `6379` | Redis |
| `REDIS_USERNAME`, `REDIS_PASSWORD`, `REDIS_SSL` | empty, empty, `false` | Set them wherever others can reach Redis |
| `COOKIE_SECURE` | `false` | `true` behind https (the chart sets it) |
| `AGENTPASS_TRUSTED_PROXIES` | empty | Addresses that may report the visitor's address |
| `AGENTPASS_CONSOLE_URL` | `http://localhost:5173` | Where admins are sent after login |
| `AGENTPASS_WEBAUTHN_RP_ID`, `AGENTPASS_WEBAUTHN_ORIGINS` | localhost | The passkey domain and page addresses |
| `AGENTPASS_INTROSPECTION_CLIENTS` | `medibot-mcp` | APIs that may ask `/introspect` and report to `/audit/events` |
| `AGENTPASS_MCP_CLIENT_ID` | empty | The one API that may use up a payment token |
| `AGENTPASS_AGENT_CALLS_PER_MINUTE` | `60` | Tool calls an agent may try in a minute (1 to 10000), until it gets a limit of its own in the console |
| `AGENTPASS_SIGNUPS_PER_IP_PER_HOUR` | `20` | New accounts per address |
| `AGENTPASS_KEY_ROTATION_CRON` | `0 15 3 * * *` | Daily key job; `-` turns it off |
| `AGENTPASS_CIBA_NTFY_TOPIC`, `AGENTPASS_CIBA_NTFY_URL` | off | A phone push that says only "an agent is waiting" |
| `PORT`, `MANAGEMENT_PORT` | `8080`, `9091` | The second one is for health and metrics: never publish it |

With a wrong Redis password, or a Redis certificate the server does not trust, AgentPass does not start at all, and the end of
its log names the reason. That is on purpose: better no server than one that cannot remember who logged out.

**Signing keys** change by themselves every 30 days, and tokens signed with the old key stay good until they expire. To change
them by hand, or at once after a leak, see [Signing key rotation](../README.md#signing-key-rotation).

The `dev` and `e2e` Spring profiles are for development. **Never turn them on in production:** `dev` adds apps with public
secrets, and `e2e` skips the passkey on approvals (it refuses to start unless the issuer is localhost).

## Watching it

Prometheus reads `/actuator/prometheus` on port 9091. The dashboard is
[`deploy/grafana/dashboard.json`](../deploy/grafana/dashboard.json) and the alert rules are
[`deploy/prometheus/alerts.yml`](../deploy/prometheus/alerts.yml): server down, more than 1% errors, slow tokens, requests
waiting for the database, many failed logins. The rules only show up in Prometheus until you connect an Alertmanager.
Give Prometheus, and nobody else, access to port 9091 with a NetworkPolicy that fits your cluster.

To follow one request, take its `X-Correlation-Id`: it is `request=` in the server's log and `correlation_id` in the audit
log.

## When something stops

Nothing is ever allowed because a check could not be made. Each row was tried on a running system
([results](final-audit/09-testing-results.md)):

| What stops | What people and apps see | Afterwards |
|---|---|---|
| Redis | Logged-in pages, agents' tokens, `/userinfo` and `/introspect` answer `503` within about 4 seconds. An app's own token (client credentials) still works | Works again within seconds; logins are kept if Redis kept its data |
| Redis is full (`maxmemory` reached) | What must write to Redis answers `503`: logins and wrong app passwords, for example. A copy of AgentPass that starts now stops with "OOM command not allowed" | Works again as soon as Redis has memory; start the stopped copy again |
| PostgreSQL | Everything that needs it answers `503` within about 5 seconds. `/jwks.json` still answers, so other APIs keep checking tokens. MediBot's tools refuse to book, order, pay or read a record, because they cannot record it | Works again within about 15 seconds |
| One copy of AgentPass | The other copy carries on, with the same logins and tokens | The copy joins again by itself |
| The MediBot tool server | MediBot says it cannot do that right now | Works again when it is back |

`503` answers carry `Retry-After: 5`, and the log line is `... refused, PostgreSQL or Redis is not available`. The readiness
check does not look at Redis or PostgreSQL. All copies share them, so taking the copies out of service would help nobody and
would stop `/jwks.json` as well; the metrics and alerts show such an outage instead.

## Backup and restore

| What | Why | How |
|---|---|---|
| PostgreSQL | Everything that lasts | `pg_dump`, daily, kept outside the cluster |
| The master key | Opens the keys and 2-step secrets in the backup | In your secret manager, **not** next to the backup |
| Redis | Sessions, waiting approvals, revoked token ids | Turn on its append-only file. If it is lost, everyone logs in again, and an access token revoked in the last 15 minutes would work until it expires |

Leave Redis's `maxmemory-policy` at `noeviction`. Some hosted services use another one: a full Redis then drops keys to make room,
and "this token is revoked" could be one of them.

Back up, and restore into an **empty** database:

```bash
docker compose -f deploy/docker-compose.yml exec -T postgres pg_dump -U agentpass -Fc agentpass > agentpass.dump

docker compose -f deploy/docker-compose.yml exec -T postgres createdb -U agentpass agentpass_restored
docker compose -f deploy/docker-compose.yml exec -T postgres \
  pg_restore -U agentpass -d agentpass_restored --exit-on-error < agentpass.dump
```

Point `DB_URL` at the restored database and start AgentPass **with the same master key**. Check three things: it starts, an old
account can log in, and `/jwks.json` shows the same `kid` as before.

## Upgrading and going back

Upgrade by changing the image tag. Copies are replaced one at a time and finish the requests they are working on.

Take a backup first: database changes go forward only. `V15` (this release) only adds an empty column, so the version before
it keeps running on the new schema and `helm rollback` is enough. When a later version changes more than that, going back
means restoring the backup.
