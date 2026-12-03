package lk.agentpass.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Set;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.DeferredCsrfToken;

/**
 * The {@code XSRF-TOKEN} cookie for the pages only. Spring Security's single-page-app CSRF set-up loads the token on
 * every request, so without this every answer without the cookie would set one, the token API ({@code /token},
 * {@code /userinfo}, {@code /introspect}...) included. Those endpoints are called by apps and APIs with client
 * credentials or a bearer token, never by our pages, and never need a CSRF token; they now never set a cookie.
 */
public class PageCsrfTokenRepository implements CsrfTokenRepository {

    private final CsrfTokenRepository delegate;
    private final Set<String> apiPaths;

    /**
     * @param apiPaths exact paths that never get the cookie
     */
    public PageCsrfTokenRepository(CsrfTokenRepository delegate, Set<String> apiPaths) {
        this.delegate = delegate;
        this.apiPaths = Set.copyOf(apiPaths);
    }

    @Override
    public CsrfToken generateToken(HttpServletRequest request) {
        return delegate.generateToken(request);
    }

    @Override
    public void saveToken(CsrfToken token, HttpServletRequest request, HttpServletResponse response) {
        if (!isApi(request)) {
            delegate.saveToken(token, request, response);
        }
    }

    @Override
    public CsrfToken loadToken(HttpServletRequest request) {
        return delegate.loadToken(request);
    }

    @Override
    public DeferredCsrfToken loadDeferredToken(HttpServletRequest request, HttpServletResponse response) {
        // The default implementation calls this.saveToken for a new token, so the API paths stay cookie-free.
        return CsrfTokenRepository.super.loadDeferredToken(request, response);
    }

    private boolean isApi(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return apiPaths.contains(path) || path.startsWith("/.well-known/");
    }
}
