# 01 — Project analysis

Final audit before the client handover on 10 January 2027. Work done on 24 December 2026, starting from commit `af5efa4`
on `main`. The earlier review ([system hardening](../review/system-hardening/10-production-readiness-report.md)) was
the starting point and is not repeated here.

**How to read this folder.** [12](12-final-handover-report.md) is the summary and the release decision.
[11](11-fixes-and-changelog.md) describes every issue once, with file, cause, fix and proof; the other files point to it by
number (`FA-01`, `FA-02`, ...). [09](09-testing-results.md) holds every test result.

## What was read and run

| Area | What |
|---|---|
| Requirements | Project documentation and work plan (64 days), page by page |
| Server | All 179 Java files in 12 packages, the 14 database migrations, settings |
| Pages | Both React apps: every page, hook, API call and style |
| MediBot | The agent and the tool server, every tool and every refusal |
| Deployment | Dockerfiles, Compose, Helm chart, CI, monitoring |
| Running system | Everything above, started in containers and used through a real browser |

## The system in short

AgentPass is one Java program with two React front ends, PostgreSQL and Redis. MediBot, an AI agent, and its tool server are
the demo. [Architecture](../architecture.md) has the picture, the packages and the main flows.

## Where the documents and the code differ

Each difference was checked in the code. None is an accident left open.

| Topic | Project documentation | Work plan | Code | Which one counts |
|---|---|---|---|---|
| User pages | Thymeleaf templates | React + TypeScript | React only. No Thymeleaf library, template or controller is left | The plan. [ADR 0003](../adr/0003-react-user-pages.md) says why |
| Social login (FR-18) | "Could" in the list, "out of scope" in section 1.4 | Optional, day 61 | Not built | Not part of this delivery |
| Order of decisions | — | ADR 0003 Redis, 0004 CIBA | 0003 React, 0004 Redis, 0005 CIBA | The code: one more decision was recorded |
| Grafana's port | — | 3001 | 3002, because MediBot already uses 3001 | The code |
| One command for everything | `docker compose up` | One `app` profile with MediBot in it | `app` for AgentPass and the console; `demo` adds MediBot | The code. MediBot's client id and secret do not exist until the seed script has made them |
| Helm install | — | `helm install agentpass deploy/helm/agentpass` with nothing else | Refuses without a database password and a master key | The code. A known password must never reach a real cluster |
| Binding a payment to its approval | The person approves a message | The same | The exact order, amount and payee are in the token (RFC 9396) | The code: it is stricter |
| Access token lifetime for agents | 15 minutes in one example, "even shorter" in the rules | — | 5 minutes | The code, following the security rule |

## Condition before this audit

Everything the earlier tests looked at passed. The problems were where no test looked: in the containers, in the running
system during a failure, and in what an auditor would ask for.

| Check at `af5efa4` | Result |
|---|---|
| Java | 852 tests passed; Checkstyle 0; SpotBugs 0 |
| User pages, console | 113 and 73 tests passed; lint clean |
| Agent, tool server, demo app | 123, 150 and 30 tests passed; ruff clean |
| Line coverage on the six core packages | 92.5% to 97.0% |
| Start the whole product with Docker | **Not possible**: no image for the console, the agent or the tool server |
| Libraries with a known critical hole | **3**: Spring Boot and Tomcat in the server, Vite in the build of both front ends |
| Handover documents | **Missing**: user guide, API reference, deployment guide, database schema, limitations, acceptance list, conformance and speed results |
