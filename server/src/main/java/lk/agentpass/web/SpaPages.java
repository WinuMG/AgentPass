package lk.agentpass.web;

import java.util.List;

/**
 * The user page routes that React Router handles ({@code src/main/frontend/src/App.tsx}).
 *
 * <p>This list is the single source of truth: {@link WebConfig} answers each route with {@code index.html}, and
 * {@code SecurityConfig} opens each route. Add a route here when a new page is added to the React app. A route may
 * be a pattern such as {@code /approve/*} (one path segment).
 */
public final class SpaPages {

    public static final List<String> ROUTES =
            List.of("/login", "/signup", "/account", "/account/totp", "/account/agents", "/mfa", "/consent",
                    "/oauth/error", "/approve", "/approve/*");

    private SpaPages() {
    }
}
