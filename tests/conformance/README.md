# OpenID conformance runs

AgentPass is tested with the OpenID Foundation conformance suite, plan **"OpenID Connect Core: Basic Certification
Profile Authorization server test"** (`oidcc-basic-certification-test-plan`: discovery, static clients,
`client_secret_basic`). Each run has a folder here (`run-1/`, ...) with:

- `config.example.json`: the plan configuration, with the client secrets left out;
- `results.md`: the date, suite version, counts and one row per module;
- `issues.md`: one issue per root cause, with its GitHub issue number;
- `raw/`: the suite's exported logs. **Git-ignored**: they contain client secrets, tokens and codes.

Failing many modules on the first run is expected; the fixes are planned for weeks 7–8.

## How the pieces connect

```
your browser ─┐
              ├─ https://localhost.emobix.co.uk:8443  →  conformance suite (Docker: nginx, server, mongodb)
suite server ─┘                                                   │
                                                                  ▼
             https://host.docker.internal:9443  →  Caddy (tests/conformance/tls-proxy)  →  AgentPass :8090
```

- The suite runs in Docker, where `localhost` is the suite itself, so AgentPass is reached as `host.docker.internal`.
- AgentPass accepts a plain-`http` issuer only for `localhost` (a security rule we keep). A small Caddy proxy
  therefore gives it `https://host.docker.internal:9443` with a certificate from Caddy's own local CA. The suite
  accepts any server certificate; the browser shows a warning once.
- AgentPass runs with its **own database** (`agentpass_conformance`) and **own master key**, so the run never mixes
  with your normal data.
- The repo's `docker-compose.yml` in the suite builds from source and publishes port 8080 on the host (taken by
  another project here), so we use the suite's **prebuilt images** (`docker-compose-prebuilt.yml`, published by the
  suite project on its GitLab registry), which only publish 8443 and 8444.

## Set up (once)

```powershell
# 1. The suite, outside the repo and outside OneDrive. LF line endings for its scripts.
mkdir C:\dev; cd C:\dev
git -c core.autocrlf=false -c http.version=HTTP/1.1 clone --depth 1 https://gitlab.com/openid/conformance-suite.git
cd C:\dev\conformance-suite
docker compose -f docker-compose-prebuilt.yml pull    # repeat if the download breaks off; finished layers are kept

# 2. A master key for the conformance database, kept next to the start script (never in git).
mkdir C:\dev\agentpass-conformance
python -c "import secrets,base64;print(base64.b64encode(secrets.token_bytes(32)).decode())" `
  > C:\dev\agentpass-conformance\master-key.txt

# 3. The AgentPass jar.
cd <repo>\server; .\mvnw.cmd package -DskipTests
```

`C:\dev\agentpass-conformance\start-agentpass.ps1` starts AgentPass for the run:

```powershell
# (creates the database agentpass_conformance once, then:)
$env:PORT = '8090'
$env:MANAGEMENT_PORT = '9191'                             # health/metrics; 9091 may be your normal AgentPass
$env:AGENTPASS_ISSUER = 'https://host.docker.internal:9443'
$env:AGENTPASS_WEBAUTHN_RP_ID = 'localhost'                # passkeys only on http://localhost:8090
$env:AGENTPASS_WEBAUTHN_ORIGINS = 'http://localhost:8090'
$env:DB_URL = 'jdbc:postgresql://localhost:5432/agentpass_conformance'
$env:AGENTPASS_MASTER_KEY = (Get-Content master-key.txt -Raw).Trim()
java -jar <repo>\server\target\agentpass-0.1.0-SNAPSHOT.jar
```

`C:\dev\agentpass-conformance\open-chrome.ps1` opens a separate Chrome profile with
`--host-resolver-rules="MAP host.docker.internal 127.0.0.1"`. Docker Desktop's entry for `host.docker.internal` in
the Windows hosts file goes stale when the network changes; this maps the name for that window only.

## Each run

```powershell
docker compose -f <repo>\tests\conformance\tls-proxy\compose.yml up -d      # HTTPS proxy on 9443
# AgentPass on another port than 8090? Set $env:AGENTPASS_PORT (e.g. '8091') before the line above.
cd C:\dev\conformance-suite; docker compose -f docker-compose-prebuilt.yml up -d
C:\dev\agentpass-conformance\start-agentpass.ps1                            # own terminal; stop your normal :8090 first
```

Check: `docker run --rm --network conformance-suite_default curlimages/curl:8.11.1 -sk
https://host.docker.internal:9443/.well-known/openid-configuration` must show
`"issuer":"https://host.docker.internal:9443"` (exactly the same as the discovery URL's origin).

Then:

1. **Accounts** (in the conformance database). Sign up an admin at `http://localhost:8090/signup`, turn on 2-step
   at `http://localhost:8090/account/totp`, and make it an admin:
   `docker exec deploy-postgres-1 psql -U agentpass -d agentpass_conformance -c "INSERT INTO user_roles
   (user_id, role) SELECT id, 'ADMIN' FROM users WHERE email = '<admin email>';"`. Sign up a second, plain **test user** in the conformance Chrome window at
   `https://host.docker.internal:9443/signup`: the suite's logins use it.
2. **Clients**, in the console (`$env:AGENTPASS_URL = "http://localhost:8090"; npm run dev` in `console/`): two
   confidential apps, `conformance-client-1` and `conformance-client-2`, scopes `openid profile email`, grants
   `authorization_code` + `refresh_token`, **Require PKCE off**, redirect URI exactly as the suite shows it:
   `https://localhost.emobix.co.uk:8443/test/a/agentpass/callback` (alias `agentpass`). Copy both secrets.
3. **Plan**: in the suite, "Create a new test plan" → *OpenID Connect Core: Basic Certification Profile
   Authorization server test*; Server metadata **discovery**, Client registration **static_client**, Client
   authentication **client_secret_basic**. Paste the JSON from `run-1/config.example.json` with the two secrets
   filled in (keep that filled-in copy outside the repo).
4. **Run every module.** When a module opens AgentPass, log in as the test user and Allow on the consent page.
   These modules ask for a **screenshot upload** of what AgentPass showed: `oidcc-response-type-missing`,
   `oidcc-prompt-login`, `oidcc-max-age-1`, `oidcc-ensure-registered-redirect-uri`,
   `oidcc-ensure-request-object-with-redirect-uri`. `oidcc-codereuse-30seconds` waits 30 seconds by itself.
5. **Export**: on the plan page, download all logs into `run-N/raw/` (git-ignored). Then write `results.md` and
   `issues.md` from them, and scan every staged file for secrets and tokens before committing.
6. **Afterwards**: rotate or delete both conformance clients' secrets in the console. Stop with
   `docker compose ... down` (suite and proxy) and Ctrl+C (AgentPass).

## Known, by design

- With "Require PKCE" off, AgentPass needs `openid` and a `nonce` on every request without PKCE (OAuth 2.1,
  Section 7.5.1). A module that sends neither PKCE nor a nonce is refused on purpose; it is recorded as a
  conscious deviation, not a bug.
- Passkeys are not offered on `https://host.docker.internal:9443` (self-made certificate); use password logins.
