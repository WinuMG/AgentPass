package lk.agentpass.authn;

import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;

/**
 * The sign-up page: {@code GET /signup} shows the form, {@code POST /signup} creates the account.
 */
@Controller
public class SignupController {

    private static final String VIEW = "signup";

    private final SignupService signupService;

    public SignupController(SignupService signupService) {
        this.signupService = signupService;
    }

    @GetMapping("/signup")
    String form(Model model) {
        return show(model, "", Map.of());
    }

    @PostMapping("/signup")
    String submit(@Valid @ModelAttribute SignupForm form, BindingResult validation, Model model) {
        Map<String, String> errors = new LinkedHashMap<>();
        validation.getFieldErrors().forEach(error -> errors.putIfAbsent(error.getField(), error.getDefaultMessage()));
        if (!errors.containsKey("password") && !form.passwordsMatch()) {
            errors.put("confirmPassword", "Passwords do not match");
        }
        if (errors.isEmpty()) {
            try {
                signupService.signup(form.email(), form.password());
                // Post/Redirect/Get: refreshing the next page does not post the form again.
                return "redirect:/login?registered";
            } catch (EmailAlreadyRegisteredException e) {
                errors.put("email", "This email is already registered");
            }
        }
        return show(model, form.email(), errors);
    }

    /** Only the email goes back to the page; passwords are never echoed. */
    private static String show(Model model, String email, Map<String, String> errors) {
        model.addAttribute("email", email);
        model.addAttribute("errors", errors);
        return VIEW;
    }
}
