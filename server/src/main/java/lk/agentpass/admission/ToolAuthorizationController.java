package lk.agentpass.admission;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import lk.agentpass.admission.ToolAnswer.TooManyCalls;
import lk.agentpass.ciba.ApprovalDetails;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.ClientAuthentication.Authenticated;
import lk.agentpass.oauth.ClientAuthentication.Failed;
import lk.agentpass.oauth.ClientAuthenticator;
import lk.agentpass.oauth.OAuthResponses;
import lk.agentpass.oauth.TrustedApis;
import lk.agentpass.web.CorrelationId;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code POST /internal/api/tool-authorizations}: a trusted API (the MediBot tool server) asks "may this tool act
 * now?", just before it acts (ADR 0007).
 *
 * <pre>
 * POST /internal/api/tool-authorizations        Authorization: Basic (the API's client id and secret)
 * {"token": "&lt;the agent's token&gt;", "action": "pay",
 *  "operation": {"type": "payment", "order_id": "ord-1", "amount": 1450, "currency": "LKR", "payee": "City Pharmacy"}}
 *
 * {"decision": "allowed", "reasonCode": "approved", "jti": "&lt;the token's id&gt;", "correlationId": "..."}
 * </pre>
 * 200 is a decision: {@code allowed}, {@code denied} or {@code approval_required}. Everything else (400, 401, 403, 503,
 * no answer) means that nothing was decided, and the API must not act. 429 with {@code Retry-After}: the agent is over
 * its limit (ADR 0009); an approval it holds is not used up.
 *
 * <p>Only {@link TrustedApis} may ask, with HTTP Basic, and the caller is checked before the question is looked at. The
 * address is for servers: it uses no cookie, and the ingress of the Helm chart does not publish it.
 */
@RestController
public class ToolAuthorizationController {

    /** A token has at most 8 KB; everything else is small. */
    static final int MAX_BODY_LENGTH = 12 * 1024;

    private static final Set<String> FIELDS = Set.of("token", "action", "operation");
    private static final Pattern ACTION = Pattern.compile("[a-z][a-z0-9_]{0,63}");

    private final ClientAuthenticator clientAuthenticator;
    private final TrustedApis trustedApis;
    private final ToolAuthorizationService service;
    private final JsonMapper json;

    public ToolAuthorizationController(ClientAuthenticator clientAuthenticator, TrustedApis trustedApis,
            ToolAuthorizationService service, JsonMapper json) {
        this.clientAuthenticator = clientAuthenticator;
        this.trustedApis = trustedApis;
        this.service = service;
        this.json = json;
    }

    @PostMapping(path = "/internal/api/tool-authorizations", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> authorize(@RequestBody(required = false) String body,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            HttpServletRequest request) {
        if (request.getQueryString() != null) {
            return invalid("Send the question in the body");
        }
        Client client;
        switch (clientAuthenticator.authenticate(authorization, new LinkedMultiValueMap<>())) {
            case Failed failed -> {
                return OAuthResponses.clientError(failed);
            }
            case Authenticated authenticated -> client = authenticated.client();
        }
        if (!trustedApis.isTrusted(client)) {
            return OAuthResponses.error(HttpStatus.FORBIDDEN, "unauthorized_client",
                    "This client may not ask about tools");
        }
        if (body == null || body.length() > MAX_BODY_LENGTH) {
            return invalid("The question is missing or too large");
        }
        JsonNode question;
        try {
            question = json.readTree(body);
        } catch (JacksonException e) {
            return invalid("The question must be a JSON object");
        }
        if (question == null || !question.isObject() || !FIELDS.containsAll(question.propertyNames())) {
            return invalid("The question must be a JSON object with token, action and operation");
        }
        String token = text(question, "token");
        String action = text(question, "action");
        if (token == null || token.isEmpty()) {
            return invalid("token is required");
        }
        if (action == null || !ACTION.matcher(action).matches()) {
            return invalid("action is missing or not valid");
        }
        ApprovalDetails operation = null;
        JsonNode asked = question.get("operation");
        if (asked != null && !asked.isNull()) {
            switch (ApprovalDetails.parseOne(asked)) {
                case ApprovalDetails.Parsed.Invalid invalid -> {
                    return invalid("operation is not valid");
                }
                case ApprovalDetails.Parsed.Valid valid -> operation = valid.details();
            }
        }
        return switch (service.authorize(client, new ToolCall(token, action, operation))) {
            case ToolDecision decision -> OAuthResponses.ok(new Answer(decision.outcome().value(),
                    decision.reasonCode(), decision.jti(), CorrelationId.current()));
            case TooManyCalls stopped -> tooMany(stopped.retryAfter());
        };
    }

    private static String text(JsonNode object, String field) {
        JsonNode value = object.get(field);
        return value != null && value.isString() ? value.asString() : null;
    }

    /** Whole seconds, rounded up: after that wait the agent's next minute has started. */
    private static ResponseEntity<?> tooMany(Duration retryAfter) {
        ResponseEntity<?> error = OAuthResponses.error(HttpStatus.TOO_MANY_REQUESTS, "rate_limited",
                "This agent is over its limit of calls a minute");
        return ResponseEntity.status(error.getStatusCode()).headers(error.getHeaders())
                .header(HttpHeaders.RETRY_AFTER, Long.toString(Math.max(1, retryAfter.plusMillis(999).toSeconds())))
                .body(error.getBody());
    }

    private static ResponseEntity<?> invalid(String description) {
        return OAuthResponses.error(HttpStatus.BAD_REQUEST, "invalid_request", description);
    }

    /**
     * @param jti           the token this answer is about; the API compares it with the token it asked about
     * @param correlationId finds this decision in the audit log
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Answer(String decision, String reasonCode, String jti, UUID correlationId) {
    }
}
