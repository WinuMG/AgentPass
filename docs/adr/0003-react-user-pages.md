# ADR 0003: User pages in React + TypeScript instead of Thymeleaf

- Status: Accepted
- Date: 2026-11-09
- Replaces: the "Thymeleaf templates" choice in Sections 4.1 and 5 of the project documentation

## Context

The project documentation planned server-rendered Thymeleaf templates for the pages people see: login,
sign-up, account, consent (Day 5, 25), CIBA approval (Day 33), passkeys (Days 16–17) and TOTP (Day 18). The admin
console is already React + TypeScript. We want one front-end technology for the whole project, typed UI code, and
component tests.

An identity server's login pages are security-critical. Whatever we choose must keep:

- the session cookie `HttpOnly`, `SameSite=Lax`, never readable by JavaScript;
- CSRF protection on every state-changing request;
- the strict Content-Security-Policy `default-src 'self'` (no inline scripts or styles);
- `/authorize` (Day 5) able to send the browser to `/login` and back on the same origin.

## Decision

- The user pages are a React 19 + TypeScript (Vite) single-page app in `server/src/main/frontend`.
- It is **served by the AgentPass server itself**, from the same origin as the API: Maven builds it with the
  `frontend-maven-plugin` (its own Node.js, so `mvnw package` and the Docker image need no local Node) and copies
  `dist/` into `classpath:/static`. `lk.agentpass.web.SpaPages` lists the page routes; each one answers with
  `index.html`, and React Router shows the page.
- The server no longer renders HTML. The `authn` package exposes a JSON API:
  `POST /api/auth/signup`, `POST /api/auth/login`, `POST /api/auth/logout`, `GET /api/account`,
  `GET /api/auth/csrf`. Errors use RFC 9457 problem details with a stable `code`.
- CSRF uses Spring Security's SPA mode (`csrf().spa()`): the token is in the readable `XSRF-TOKEN` cookie
  (`SameSite=Lax`) and must come back in the `X-XSRF-TOKEN` header. The token is replaced at login and logout.
- The API accepts only `application/json`, so a plain HTML form on another site cannot submit to it.
- The admin console stays a separate app (`console/`): admin-only, different audience, can be deployed elsewhere.
- Thymeleaf is removed from the build.

## Consequences

- One UI stack (React + TypeScript) for user pages and console; pages get Vitest + Testing Library tests.
- The session stays in an `HttpOnly` cookie; JavaScript never handles passwords beyond sending them once to
  `/api/auth/login`, and never handles tokens.
- Pages need JavaScript. This is acceptable for an identity server whose passkey flow needs JavaScript anyway.
- Later days change shape: consent, approval, passkey and TOTP pages become React pages calling JSON endpoints
  (the OAuth endpoints `/authorize` and `/token` themselves are unchanged: `/authorize` redirects to the React
  login page, and back when the login answer's `next` says so).
- The OpenID conformance suite drives login through a browser; if its automated browser cannot run the React
  pages, use its manual-login mode (log in yourself when it shows the URL).
- Every new page route must be added to both `SpaPages.ROUTES` (server) and `src/routes.ts` (React).
- `mvnw package` downloads Node.js once into `server/target`. For fast backend-only runs:
  `mvnw verify -Dskip.installnodenpm -Dskip.npm`.
