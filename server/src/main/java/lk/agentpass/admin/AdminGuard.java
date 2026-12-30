package lk.agentpass.admin;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SessionLogin;
import lk.agentpass.authn.SessionUser;
import lk.agentpass.authn.User;
import lk.agentpass.authn.UserRepository;
import lk.agentpass.roles.Role;
import lk.agentpass.roles.UserRoles;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import tools.jackson.databind.json.JsonMapper;

/**
 * The gate of the admin API ({@code /admin/api/**}, FR-09, ADR 0006). Every request needs a logged-in person with a
 * console role, a strong login (passkey, or password + TOTP), and the permission the endpoint names:
 * <ul>
 *   <li>401 {@code not_logged_in}: no logged-in user ("who are you?");</li>
 *   <li>403 {@code forbidden}: logged in, but without a console role, or disabled ("I know you, but no");</li>
 *   <li>403 {@code strong_login_required}: a console user who logged in with a password only;</li>
 *   <li>403 {@code not_allowed}: none of their roles allows this ({@link RequiresPermission}). An endpoint that names
 *       no permission is refused for everyone.</li>
 * </ul>
 * The roles are read from the database on every request, never cached in the session, so taking a role away works at
 * once.
 */
@Component
public class AdminGuard implements HandlerInterceptor {

    private static final String USER_ATTRIBUTE = AdminGuard.class.getName() + ".user";

    private final UserRepository users;
    private final UserRoles userRoles;
    private final JsonMapper json;

    public AdminGuard(UserRepository users, UserRoles userRoles, JsonMapper json) {
        this.users = users;
        this.userRoles = userRoles;
        this.json = json;
    }

    /** The person making this request and what they may do; only valid inside the admin API. */
    static ConsoleUser currentUser(HttpServletRequest request) {
        return (ConsoleUser) request.getAttribute(USER_ATTRIBUTE);
    }

    /** Only the account of {@link #currentUser}, for the audit log. */
    static User currentAdmin(HttpServletRequest request) {
        return currentUser(request).user();
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        Optional<User> user = SessionUser.of(request).flatMap(session -> users.findById(session.userId()));
        if (user.isEmpty()) {
            return refuse(request, response, HttpStatus.UNAUTHORIZED, "not_logged_in", "Please log in");
        }
        Set<Role> roles = userRoles.of(user.get().getId());
        if (roles.isEmpty() || user.get().isDisabled()) {
            return refuse(request, response, HttpStatus.FORBIDDEN, "forbidden",
                    "Your account may not use the admin console");
        }
        if (!SessionLogin.isStrong(request.getSession(false).getAttribute(SessionKeys.LOGIN_METHOD))) {
            return refuse(request, response, HttpStatus.FORBIDDEN, "strong_login_required",
                    "Log in with a passkey or 2-step verification to use the admin console");
        }
        ConsoleUser caller = new ConsoleUser(user.get(), roles);
        // Anything but a controller method is an address that does not exist: Spring answers it with 404.
        if (handler instanceof HandlerMethod method && !allowed(caller, method)) {
            return refuse(request, response, HttpStatus.FORBIDDEN, "not_allowed", "Your role does not allow this");
        }
        request.setAttribute(USER_ATTRIBUTE, caller);
        return true;
    }

    private static boolean allowed(ConsoleUser caller, HandlerMethod method) {
        RequiresPermission required = method.getMethodAnnotation(RequiresPermission.class);
        return required != null && caller.may(required.value());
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
