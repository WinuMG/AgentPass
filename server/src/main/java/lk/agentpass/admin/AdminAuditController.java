package lk.agentpass.admin;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditQueries.Filter;
import lk.agentpass.audit.AuditQueries.Row;
import lk.agentpass.audit.AuditQueries;
import lk.agentpass.audit.AuditResult;
import lk.agentpass.roles.Permission;
import lk.agentpass.web.ApiProblems;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Searching the audit log in the console (FR-15). {@link AdminGuard} has already checked the caller.
 *
 * <ul>
 *   <li>{@code GET /admin/api/audit/options}: the event types and results, for the filters.</li>
 *   <li>{@code GET /admin/api/audit?type&userId&agentId&from&to&result&page&size}: newest first; size at most
 *       {@value AuditQueries#MAX_PAGE_SIZE}. {@code from} and {@code to} are ISO-8601 instants, both inclusive. A
 *       filter that does not parse is a 400 with field errors, never silently ignored.</li>
 * </ul>
 */
@RestController
public class AdminAuditController {

    private final AuditQueries queries;

    public AdminAuditController(AuditQueries queries) {
        this.queries = queries;
    }

    @GetMapping("/admin/api/audit/options")
    @RequiresPermission(Permission.AUDIT_READ)
    Options options() {
        return new Options(AuditEventType.names(), AuditResult.names());
    }

    @GetMapping("/admin/api/audit")
    @RequiresPermission(Permission.AUDIT_READ)
    ResponseEntity<?> search(@RequestParam(defaultValue = "") String type,
            @RequestParam(defaultValue = "") String userId, @RequestParam(defaultValue = "") String agentId,
            @RequestParam(defaultValue = "") String from, @RequestParam(defaultValue = "") String to,
            @RequestParam(defaultValue = "") String result, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "" + AuditQueries.DEFAULT_PAGE_SIZE) int size) {
        Map<String, String> errors = new LinkedHashMap<>();
        Optional<AuditEventType> eventType = AuditEventType.of(type);
        if (!type.isEmpty() && eventType.isEmpty()) {
            errors.put("type", "Unknown event type");
        }
        Optional<AuditResult> outcome = AuditResult.of(result);
        if (!result.isEmpty() && outcome.isEmpty()) {
            errors.put("result", "Unknown result");
        }
        UUID user = uuid(userId, "userId", errors);
        UUID agent = uuid(agentId, "agentId", errors);
        Instant since = instant(from, "from", errors);
        Instant until = instant(to, "to", errors);
        if (since != null && until != null && since.isAfter(until)) {
            errors.put("to", "Must not be before \"from\"");
        }
        if (!errors.isEmpty()) {
            return ApiProblems.validation(errors);
        }
        AuditQueries.Page found = queries.search(new Filter(eventType.orElse(null), user, agent, since, until,
                outcome.orElse(null)), page, size);
        return ResponseEntity.ok(new PageView<Row>(found.items(), found.page(), found.size(), found.total()));
    }

    private static UUID uuid(String value, String field, Map<String, String> errors) {
        if (value.isEmpty()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            errors.put(field, "Not a valid id");
            return null;
        }
    }

    private static Instant instant(String value, String field, Map<String, String> errors) {
        if (value.isEmpty()) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException e) {
            errors.put(field, "Use an ISO-8601 time such as 2026-12-07T10:00:00Z");
            return null;
        }
    }

    /** What the filters can offer. */
    record Options(List<String> types, List<String> results) {
    }
}
