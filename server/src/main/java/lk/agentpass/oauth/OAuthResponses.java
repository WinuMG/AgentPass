package lk.agentpass.oauth;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.Optional;
import lk.agentpass.oauth.ClientAuthentication.Failed;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

/**
 * The answer format shared by the OAuth endpoints ({@code /token}, {@code /revoke}, {@code /introspect}):
 * errors as {@code {"error": "...", "error_description": "..."}} (RFC 6749, Section 5.2) and
 * {@code Cache-Control: no-store} on every answer. Descriptions are fixed texts, never parts of the request.
 */
public final class OAuthResponses {

    private OAuthResponses() {
    }

    /**
     * The form of a request; an empty body (Spring passes {@code null}) is an empty form, so a missing parameter is
     * reported as an OAuth {@code invalid_request} like any other.
     */
    public static MultiValueMap<String, String> formOrEmpty(MultiValueMap<String, String> form) {
        return form != null ? form : new LinkedMultiValueMap<>();
    }

    /**
     * The checks every form-encoded OAuth request must pass before anything else: no parameters in the URL (they
     * end up in logs and browser history, OAuth 2.1 Section 3.2) and no repeated parameter.
     *
     * @return the error answer, or empty when the request shape is fine
     */
    public static Optional<ResponseEntity<?>> malformed(HttpServletRequest request,
            MultiValueMap<String, String> form) {
        if (request.getQueryString() != null) {
            return Optional.of(error(HttpStatus.BAD_REQUEST, "invalid_request",
                    "Send the parameters in the request body"));
        }
        if (form.values().stream().anyMatch(values -> values.size() > 1)) {
            return Optional.of(error(HttpStatus.BAD_REQUEST, "invalid_request", "A parameter is repeated"));
        }
        return Optional.empty();
    }

    /** 401 {@code invalid_client} (with a Basic challenge when Basic was tried), or 400 for a malformed attempt. */
    public static ResponseEntity<?> clientError(Failed failed) {
        if (failed.tooManyAttempts()) {
            return noStore(ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS))
                    .header(HttpHeaders.RETRY_AFTER, Long.toString(ClientAuthLimiter.WINDOW.toSeconds()))
                    .body(new OAuthError(failed.error(), failed.description()));
        }
        if (!"invalid_client".equals(failed.error())) {
            return error(HttpStatus.BAD_REQUEST, failed.error(), failed.description());
        }
        ResponseEntity.BodyBuilder builder = noStore(ResponseEntity.status(HttpStatus.UNAUTHORIZED));
        if (failed.usedBasic()) {
            builder.header(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"agentpass\"");
        }
        return builder.body(new OAuthError(failed.error(), failed.description()));
    }

    public static ResponseEntity<?> error(HttpStatus status, String error, String description) {
        return noStore(ResponseEntity.status(status)).body(new OAuthError(error, description));
    }

    /** A 200 JSON answer. */
    public static ResponseEntity<?> ok(Object body) {
        return noStore(ResponseEntity.ok()).body(body);
    }

    /** A 200 with no body (RFC 7009). */
    public static ResponseEntity<?> okEmpty() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header(HttpHeaders.PRAGMA, "no-cache").build();
    }

    public static ResponseEntity.BodyBuilder noStore(ResponseEntity.BodyBuilder builder) {
        return builder
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.PRAGMA, "no-cache");
    }

    /** RFC 6749, Section 5.2. */
    public record OAuthError(
            @JsonProperty("error") String error,
            @JsonProperty("error_description") String errorDescription) {

        public Map<String, String> asMap() {
            return Map.of("error", error, "error_description", errorDescription);
        }
    }
}
