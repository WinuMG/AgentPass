package lk.agentpass.admin;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
 *   <li>{@code GET /admin/api/audit?id&type&userId&agentId&from&to&result&page&size}: newest first; size at most
 *       {@value AuditQueries#MAX_PAGE_SIZE}. {@code id} is one row, {@code from} and {@code to} are ISO-8601 instants,
 *       both inclusive. A filter that does not parse is a 400 with field errors, never silently ignored.</li>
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
    ResponseEntity<?> search(@RequestParam(required = false) Long id, @RequestParam(defaultValue = "") String type,
            @RequestParam(defaultValue = "") String userId, @RequestParam(defaultValue = "") String agentId,
            @RequestParam(defaultValue = "") String from, @RequestParam(defaultValue = "") String to,
            @RequestParam(defaultValue = "") String result, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "" + AuditQueries.DEFAULT_PAGE_SIZE) int size) {
        QueryValues values = new QueryValues();
        Map<String, String> errors = values.problems();
        Optional<AuditEventType> eventType = AuditEventType.of(type);
        if (!type.isEmpty() && eventType.isEmpty()) {
            errors.put("type", "Unknown event type");
        }
        Optional<AuditResult> outcome = AuditResult.of(result);
        if (!result.isEmpty() && outcome.isEmpty()) {
            errors.put("result", "Unknown result");
        }
        UUID user = values.uuid(userId, "userId");
        UUID agent = values.uuid(agentId, "agentId");
        Instant since = values.instant(from, "from");
        Instant until = values.instant(to, "to");
        if (since != null && until != null && since.isAfter(until)) {
            errors.put("to", "Must not be before \"from\"");
        }
        if (!errors.isEmpty()) {
            return ApiProblems.validation(errors);
        }
        AuditQueries.Page found = queries.search(new Filter(id, eventType.map(Set::of).orElse(Set.of()), user, agent,
                since, until, outcome.orElse(null)), page, size);
        return ResponseEntity.ok(new PageView<Row>(found.items(), found.page(), found.size(), found.total()));
    }

    /** What the filters can offer. */
    record Options(List<String> types, List<String> results) {
    }
}
