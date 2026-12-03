# Security checks (Day 56)

Three checks, besides the JUnit attacker tests in
[`SecurityChecklistTest`](../../server/src/test/java/lk/agentpass/security/SecurityChecklistTest.java) (one per item of
the documentation's checklist, plus CSRF, form posts, headers and caching). Run them before a release.

## 1. OWASP ZAP baseline scan

ZAP looks at AgentPass's answers like an attacker's browser (headers, cookies, pages) without attacking it.
AgentPass must run from the jar (here on port 8091; 8080 is taken on this computer):

```powershell
docker run --rm -v "${PWD}/tests/security:/zap/wrk:rw" -t ghcr.io/zaproxy/zaproxy:stable `
  zap-baseline.py -t http://host.docker.internal:8091/login -r zap-report.html
```

The report is saved as [`zap-report.html`](zap-report.html). Every High and Medium finding is fixed, each with a test
in `SecurityChecklistTest`; each Low finding that stays is explained in
[docs/threat-model.md](../../docs/threat-model.md) ("Accepted risks and gaps").

Fixed for this scan (`config/SecurityConfig`, tested by
`SecurityChecklistTest.pagesAndApiAnswersCarryTheSecurityHeaders`): the Content-Security-Policy now also sets
`base-uri 'self'` and `object-src 'none'` (they do not fall back to `default-src`), plus a `Permissions-Policy`
(no camera, microphone, location or payment; passkeys allowed) and `Cross-Origin-Opener-Policy: same-origin`.

## 2. No secrets in the logs

After a full demo run (`tests/e2e`, see [docs/demo](../../docs/demo/README.md)) with each service's output saved to a
file, search the logs for tokens, passwords and secrets:

```powershell
python tests/security/check_logs.py logs/
```

It finds JWTs (`eyJ...`), the word "password", bearer and Basic credentials, OAuth form fields that carry secrets,
TOTP links, the dev secrets, and every password and secret in `scripts/.demo-seed.json`. It prints each hit masked and
exits with 1. The answer to a hit is to fix the logging, never the check. Run it on a trace exported from Tempo
(Grafana → Explore → Tempo → a trace → Export) as well: traces must not carry secrets either.

## 3. The threat model names real tests

```powershell
python tests/security/check_threat_model.py
```

Every test named in [docs/threat-model.md](../../docs/threat-model.md) must exist; a renamed or deleted test makes
it fail.
