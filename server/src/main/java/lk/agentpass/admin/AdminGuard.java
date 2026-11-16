package lk.agentpass.admin;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SessionLogin;
import lk.agentpass.authn.SessionUser;
import lk.agentpass.authn.User;
import lk.agentpass.authn.UserRepository;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import tools.jackson.databind.json.JsonMapper;

/**
 * The gate of the admin API ({@code /admin/api/**}, FR-09). Every request needs a logged-in admin whose session
 * logged in strongly (passkey, or password + TOTP):
 * <ul>
 *   <li>401 {@code not_logged_in}: no logged-in user ("who are you?");</li>
 *   <li>403 {@code forbidden}: logged in, but not an admin or disabled ("I know you, but no");</li>
 *   <li>403 {@code strong_login_required}: an admin who logged in with a password only.</li>
 * </ul>
 * The admin flag is read from the database on every request, never cached in the session, so taking admin rights
 * away works at once.
 */
@Component
public class AdminGuard implements HandlerInterceptor {

    private static final String ADMIN_ATTRIBUTE = AdminGuard.class.getName() + ".admin";

    private final UserRepository users;
    private final JsonMapper json;

    public AdminGuard(UserRepository users, JsonMapper json) {
        this.users = users;
        this.json = json;
    }

    /** The admin making this request; only valid inside the admin API. */
    static User currentAdmin(HttpServletRequest request) {
        return (User) request.getAttribute(ADMIN_ATTRIBUTE);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        Optional<User> user = SessionUser.of(request).flatMap(session -> users.findById(session.userId()));
        if (user.isEmpty()) {
            return refuse(request, response, HttpStatus.UNAUTHORIZED, "not_logged_in", "Please log in");
        }
        if (!user.get().isAdmin() || user.get().isDisabled()) {
            return refuse(request, response, HttpStatus.FORBIDDEN, "forbidden", "Your account is not an admin");
        }
        if (!SessionLogin.isStrong(request.getSession(false).getAttribute(SessionKeys.LOGIN_METHOD))) {
            return refuse(request, response, HttpStatus.FORBIDDEN, "strong_login_required",
                    "Log in with a passkey or 2-step verification to use the admin console");
        }
        request.setAttribute(ADMIN_ATTRIBUTE, user.get());
        return true;
    }

    /** The same RFC 9457 shape as {@code web.ApiProblems}, written by hand because no controller runs. */
    private boolean refuse(HttpServletRequest request, HttpServletResponse response, HttpStatus status, String code,
            String detail) throws IOException {
        Map<String, Object> problem = new LinkedHashMap<>();
        problem.put("type", "about:blank");
        problem.put("title", status.getReasonPhrase());
        problem.put("status", status.value());
        problem.put("detail", detail);
        problem.put("instance", request.getRequestURI());
        problem.put("code", code);
        response.setStatus(status.value());
        response.setContentType("application/problem+json");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        // Bytes, not getWriter(): the writer would encode (and label) the body as ISO-8859-1.
        response.getOutputStream().write(json.writeValueAsBytes(problem));
        return false;
    }
}
