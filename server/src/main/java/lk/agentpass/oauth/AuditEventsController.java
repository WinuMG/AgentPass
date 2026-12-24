package lk.agentpass.oauth;

import jakarta.servlet.http.HttpServletRequest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import lk.agentpass.agents.Agent;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditResult;
import lk.agentpass.audit.AuditService;
import lk.agentpass.oauth.ClientAuthentication.Authenticated;
import lk.agentpass.oauth.ClientAuthentication.Failed;
import org.springframework.http.CacheControl;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code POST /audit/events}: a trusted API (the MediBot MCP server) reports what an agent did there: a tool call it
 * is about to run, or one it blocked. Both show up in the console's Audit page next to AgentPass's own events (FR-15).
 *
 * <pre>
 * POST /audit/events                       Authorization: Basic (the API's client id and secret)
 * {"type": "mcp.access_denied", "user": "&lt;sub&gt;", "agent": "&lt;act.sub&gt;", "client": "&lt;client_id&gt;",
 *  "tool": "get_patient_record", "reason": "not_own_record", "scope": "records:read"}
 * </pre>
 * {@code mcp.access_granted} is the same without {@code reason}.
 *
 * <p>Rules, so the endpoint cannot be used to forge or bury history:
 * <ul>
 *   <li>Only {@link TrustedApis}, with HTTP Basic. The caller is checked before the body is even read.</li>
 *   <li>Only the event types in {@link #REPORTABLE}, each with its own fixed result: a caller can neither choose the
 *       result nor write any AgentPass event such as {@code login.success}.</li>
 *   <li>Every field has a fixed shape and length; a bad one is a 400 naming the field, never echoing it. The API that
 *       reported it is stored as {@code reported_by}.</li>
 * </ul>
 * The answer is 204 with no body, sent once the row is saved: an API that must not act without a record waits for it.
 */
@RestController
public class AuditEventsController {

    static final int MAX_BODY_LENGTH = 4096;

    /** The events an API may report, with the result each is always written with. */
    static final Map<String, AuditResult> REPORTABLE = Map.of(
            AuditEventType.MCP_ACCESS_GRANTED.eventType(), AuditResult.SUCCESS,
            AuditEventType.MCP_ACCESS_DENIED.eventType(), AuditResult.DENIED);

    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    /** A client id: printable ASCII without spaces, as client ids are (RFC 6749, Appendix A.1). */
    private static final Pattern CLIENT_ID = Pattern.compile("[\\x21-\\x7E]{1,100}");
    private static final Pattern TOOL = Pattern.compile("[a-z][a-z0-9_]{0,63}");
    private static final Pattern REASON = Pattern.compile("[a-z][a-z0-9_]{0,39}");
    private static final Pattern SCOPE = Pattern.compile("[A-Za-z0-9:._-]{1,64}");

    private final ClientAuthenticator clientAuthenticator;
    private final TrustedApis trustedApis;
    private final AgentAccess agents;
    private final AuditService audit;
    private final JsonMapper json;

    public AuditEventsController(ClientAuthenticator clientAuthenticator, TrustedApis trustedApis, AgentAccess agents,
            AuditService audit, JsonMapper json) {
        this.clientAuthenticator = clientAuthenticator;
        this.trustedApis = trustedApis;
        this.agents = agents;
        this.audit = audit;
        this.json = json;
    }

    @PostMapping(path = "/audit/events", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> report(@RequestBody(required = false) String body,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            HttpServletRequest request) {
        if (request.getQueryString() != null) {
            return OAuthResponses.error(HttpStatus.BAD_REQUEST, "invalid_request", "Send the event in the body");
        }
        Client client;
        // The body is JSON, so the API proves who it is with HTTP Basic only (no client_secret in a form).
        switch (clientAuthenticator.authenticate(authorization, new LinkedMultiValueMap<>())) {
            case Failed failed -> {
                return OAuthResponses.clientError(failed);
            }
            case Authenticated authenticated -> client = authenticated.client();
        }
        if (!trustedApis.isTrusted(client)) {
            return OAuthResponses.error(HttpStatus.FORBIDDEN, "unauthorized_client",
                    "This client may not report audit events");
        }
        if (body == null || body.length() > MAX_BODY_LENGTH) {
            return invalid("The event is missing or too large");
        }
        Map<?, ?> fields;
        try {
            fields = json.readValue(body, Map.class);
        } catch (JacksonException e) {
            fields = null;
        }
        if (fields == null) {
            return invalid("The event must be a JSON object");
        }

        String eventType = text(fields, "type");
        AuditResult result = eventType == null ? null : REPORTABLE.get(eventType);
        if (result == null) {
            return invalid("type is not an event an API may report");
        }
        boolean refused = result == AuditResult.DENIED;
        if (!refused && fields.get("reason") != null) {
            return invalid("reason is only for a refused call");
        }
        Field user = field(fields, "user", UUID_TEXT, false);
        Field agent = field(fields, "agent", CLIENT_ID, false);
        Field tokenClient = field(fields, "client", CLIENT_ID, false);
        Field tool = field(fields, "tool", TOOL, true);
        Field reason = field(fields, "reason", REASON, refused);
        Field scope = field(fields, "scope", SCOPE, false);
        for (Field each : List.of(user, agent, tokenClient, tool, reason, scope)) {
            if (!each.valid()) {
                return invalid(each.name() + " is missing or not valid");
            }
        }

        UUID agentId = agent.value() == null ? null : agents.agentOf(agent.value()).map(Agent::getId).orElse(null);
        String clientId = tokenClient.value() != null ? tokenClient.value() : agent.value();
        Map<String, Object> details = new HashMap<>();
        details.put("tool", tool.value());
        details.put("reported_by", client.getId());
        if (refused) {
            details.put("reason", reason.value());
        }
        audit.record(AuditEvent.of(AuditEventType.of(eventType).orElseThrow())
                .withUser(user.value() == null ? null : UUID.fromString(user.value()))
                .withAgent(agentId, clientId)
                .withScopes(scope.value() == null ? null : List.of(scope.value()))
                .withResult(result)
                .withDetails(details));
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    private static ResponseEntity<?> invalid(String description) {
        return OAuthResponses.error(HttpStatus.BAD_REQUEST, "invalid_request", description);
    }

    /** The field's text; {@code null} when it is absent, JSON null or not text. */
    private static String text(Map<?, ?> fields, String name) {
        return fields.get(name) instanceof String value ? value : null;
    }

    /** An absent or null optional field is valid; anything present must be text of the given shape. */
    private static Field field(Map<?, ?> fields, String name, Pattern shape, boolean required) {
        Object value = fields.get(name);
        if (value == null) {
            return new Field(name, null, !required);
        }
        boolean valid = value instanceof String text && shape.matcher(text).matches();
        return new Field(name, valid ? (String) value : null, valid);
    }

    private record Field(String name, String value, boolean valid) {
    }
}
