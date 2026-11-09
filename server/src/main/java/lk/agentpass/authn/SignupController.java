package lk.agentpass.authn;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.util.LinkedHashMap;
import java.util.Map;
import lk.agentpass.web.ApiProblems;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sign-up API used by the React sign-up page.
 *
 * <ul>
 *   <li>201 {@code {"email": ...}}: account created</li>
 *   <li>400 {@code validation_failed} with {@code errors} per field</li>
 *   <li>409 {@code email_taken}</li>
 * </ul>
 */
@RestController
public class SignupController {

    private final SignupService signupService;
    private final Validator validator;

    public SignupController(SignupService signupService, Validator validator) {
        this.signupService = signupService;
        this.validator = validator;
    }

    @PostMapping("/api/auth/signup")
    ResponseEntity<?> signup(@RequestBody SignupRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        for (ConstraintViolation<SignupRequest> violation : validator.validate(request)) {
            errors.putIfAbsent(violation.getPropertyPath().toString(), violation.getMessage());
        }
        if (!errors.containsKey("password") && !request.passwordsMatch()) {
            errors.put("confirmPassword", "Passwords do not match");
        }
        if (!errors.isEmpty()) {
            return ApiProblems.validation(errors);
        }
        try {
            User user = signupService.signup(request.email(), request.password());
            return ResponseEntity.status(HttpStatus.CREATED).body(new SignupResponse(user.getEmail()));
        } catch (EmailAlreadyRegisteredException e) {
            return ApiProblems.problem(HttpStatus.CONFLICT, "email_taken", "This email is already registered");
        }
    }

    /** Answer of a successful sign-up. */
    record SignupResponse(String email) {
    }
}
