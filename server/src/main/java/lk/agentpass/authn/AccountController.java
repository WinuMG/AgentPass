package lk.agentpass.authn;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * The logged-in user's account page. Later days add passkeys, TOTP and connected agents here.
 */
@Controller
public class AccountController {

    private final UserRepository users;

    public AccountController(UserRepository users) {
        this.users = users;
    }

    @GetMapping("/account")
    String account(HttpServletRequest request, Model model) {
        HttpSession session = request.getSession(false);
        if (session == null || !(session.getAttribute(SessionKeys.USER_ID) instanceof UUID userId)) {
            return "redirect:/login";
        }
        Optional<User> user = users.findById(userId);
        if (user.isEmpty()) {
            // The account was deleted while this session was open.
            session.invalidate();
            return "redirect:/login";
        }
        model.addAttribute("email", user.get().getEmail());
        return "account";
    }
}
