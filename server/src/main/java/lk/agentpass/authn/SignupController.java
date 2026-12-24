package lk.agentpass.authn;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditResult;
import lk.agentpass.audit.AuditService;
import lk.agentpass.web.ApiProblems;
import lk.agentpass.web.FixedWindowCounter;
import org.springframework.beans.factory.annotation.Value;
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
 *   <li>429 {@code too_many_attempts}: too many sign-ups from this address in the last hour</li>
 * </ul>
 * 409 tells anyone whether an email has an account. AgentPass sends no email, so it cannot say that privately; the
 * limit keeps the answer from being used to test a long list of addresses, and each attempt from costing a password
 * hash without end.
 */
@RestController
public class SignupController {

    static final int DEFAULT_MAX_PER_HOUR = 20;

    private final SignupService signupService;
    private final Validator validator;
    private final FixedWindowCounter counters;
    private final AuditService audit;
    private final int maxPerHour;

    public SignupController(SignupService signupService, Validator validator, FixedWindowCounter counters,
            AuditService audit, @Value("${agentpass.signups-per-ip-per-hour:" + DEFAULT_MAX_PER_HOUR + "}")
            int maxPerHour) {
        this.signupService = signupService;
        this.validator = validator;
        this.counters = counters;
        this.audit = audit;
        this.maxPerHour = maxPerHour;
    }

    @PostMapping("/api/auth/signup")
    ResponseEntity<?> signup(@RequestBody SignupRequest request, HttpServletRequest http) {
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
        // Counted once the form is right: a typing mistake neither hashes a password nor looks an email up.
        long attempts = counters.increment("signup:ip:" + http.getRemoteAddr(), Duration.ofHours(1));
        if (attempts > maxPerHour) {
            if (attempts == maxPerHour + 1L) {
                audit.record(AuditEvent.of(AuditEventType.SIGNUP_RATE_LIMITED).withResult(AuditResult.BLOCKED));
            }
            return ApiProblems.problem(HttpStatus.TOO_MANY_REQUESTS, "too_many_attempts",
                    "Too many sign-ups from this address. Please try again in an hour.");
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
