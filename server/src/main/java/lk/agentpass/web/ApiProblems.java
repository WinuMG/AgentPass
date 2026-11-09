package lk.agentpass.web;

import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

/**
 * Builds API error answers in the RFC 9457 "problem details" format ({@code application/problem+json}).
 *
 * <p>Every answer has a stable machine-readable {@code code} (the React pages switch on it) and a human
 * {@code detail} message (the pages show it). Validation errors add {@code errors}: field name to message.
 */
public final class ApiProblems {

    private ApiProblems() {
    }

    /** A problem with a code and a message for the user. */
    public static ResponseEntity<ProblemDetail> problem(HttpStatus status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty("code", code);
        return ResponseEntity.status(status).body(problem);
    }

    /** 400 with one message per invalid field. */
    public static ResponseEntity<ProblemDetail> validation(Map<String, String> fieldErrors) {
        ResponseEntity<ProblemDetail> response =
                problem(HttpStatus.BAD_REQUEST, "validation_failed", "Please correct the highlighted fields");
        ProblemDetail body = response.getBody();
        if (body != null) {
            body.setProperty("errors", fieldErrors);
        }
        return response;
    }
}
