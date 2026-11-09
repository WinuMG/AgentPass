package lk.agentpass.authn;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Password login and logout pages. Spring Security's own login and logout are switched off: this controller owns
 * the AgentPass session (see {@link SessionKeys}).
 */
@Controller
public class LoginController {

    static final String INVALID_CREDENTIALS = "Email or password is wrong";
    static final String TOO_MANY_ATTEMPTS = "Too many attempts, try again later";

    private static final String VIEW = "login";

    private final LoginService loginService;
    private final Clock clock;

    public LoginController(LoginService loginService, Clock clock) {
        this.loginService = loginService;
        this.clock = clock;
    }

    @GetMapping("/login")
    String form(@RequestParam(required = false) String registered,
                @RequestParam(required = false) String logout,
                Model model) {
        if (registered != null) {
            model.addAttribute("info", "Account created, please log in");
        } else if (logout != null) {
            model.addAttribute("info", "You have been logged out");
        }
        model.addAttribute("email", "");
        return VIEW;
    }

    @PostMapping("/login")
    String login(@RequestParam(defaultValue = "") String email,
                 @RequestParam(defaultValue = "") String password,
                 HttpServletRequest request,
                 Model model) {
        LoginResult result = loginService.login(email, password, request.getRemoteAddr());
        return switch (result) {
            case LoginResult.Success success -> {
                startSession(request, success.userId());
                // TODO(day5): when login started from /authorize, go back there instead.
                yield "redirect:/account";
            }
            case LoginResult.InvalidCredentials invalid -> showError(model, email, INVALID_CREDENTIALS);
            case LoginResult.Blocked blocked -> showError(model, email, TOO_MANY_ATTEMPTS);
        };
    }

    @PostMapping("/logout")
    String logout(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        return "redirect:/login?logout";
    }

    private void startSession(HttpServletRequest request, UUID userId) {
        // A new session id at login stops session fixation: an id an attacker planted before login is now useless.
        if (request.getSession(false) != null) {
            request.changeSessionId();
        }
        HttpSession session = request.getSession(true);
        session.setAttribute(SessionKeys.USER_ID, userId);
        session.setAttribute(SessionKeys.AUTH_TIME, clock.instant());
        session.setAttribute(SessionKeys.LOGIN_METHOD, "password");
    }

    /** Shows the page again with one message; the email is kept, the password never. */
    private static String showError(Model model, String email, String message) {
        model.addAttribute("error", message);
        model.addAttribute("email", EmailAddress.normalize(email));
        return VIEW;
    }
}
