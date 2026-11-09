package lk.agentpass.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.stereotype.Component;

/**
 * Replaces the CSRF token when the logged-in user changes (login, logout), so a token that was handed out before
 * cannot be reused afterwards. Spring Security does this for its own login; AgentPass has its own login, so it
 * does it here.
 */
@Component
public class CsrfTokens {

    private final CsrfTokenRepository repository;

    public CsrfTokens(CsrfTokenRepository repository) {
        this.repository = repository;
    }

    /** Writes a brand-new {@code XSRF-TOKEN} cookie into this response. */
    public void rotate(HttpServletRequest request, HttpServletResponse response) {
        repository.saveToken(repository.generateToken(request), request, response);
    }
}
