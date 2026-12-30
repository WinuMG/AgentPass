package lk.agentpass.admin;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditQueries;
import lk.agentpass.audit.AuditQueries.AgentCount;
import lk.agentpass.audit.AuditQueries.Filter;
import lk.agentpass.audit.AuditQueries.Row;
import lk.agentpass.roles.Permission;
import lk.agentpass.web.ApiProblems;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * What AgentPass stopped, for the Security page. {@link AdminGuard} has already checked the caller.
 *
 * <ul>
 *   <li>{@code GET /admin/api/security/summary?from&to}: how often a tool call was refused, a limit was reached and an
 *       agent was suspended, and the agents that were refused most.</li>
 *   <li>{@code GET /admin/api/security/events?from&to&type&page&size}: those events, newest first.</li>
 * </ul>
 * Everything is counted by the database from the audit log, so each number is the number of rows the audit log shows
 * for the same event and time. {@code from} and {@code to} are ISO-8601 instants, both inclusive; without them it is
 * the last 24 hours. At most {@value #MAX_DAYS} days.
 */
@RestController
public class AdminSecurityController {

    static final int MAX_DAYS = 30;
    /** So many agents are named in the summary. */
    static final int TOP_AGENTS = 5;

    private static final Set<AuditEventType> EVENTS = EnumSet.of(AuditEventType.MCP_ACCESS_DENIED,
            AuditEventType.AGENT_LIMIT_REACHED, AuditEventType.AGENT_SUSPENDED);
    /** An hour more than the 30 days: the browser's clock is never exactly ours. */
    private static final Duration LONGEST = Duration.ofDays(MAX_DAYS).plusHours(1);

    private final AuditQueries queries;
    private final Clock clock;

    public AdminSecurityController(AuditQueries queries, Clock clock) {
        this.queries = queries;
        this.clock = clock;
    }

    @GetMapping("/admin/api/security/summary")
    @RequiresPermission(Permission.AUDIT_READ)
    ResponseEntity<?> summary(@RequestParam(defaultValue = "") String from,
            @RequestParam(defaultValue = "") String to) {
        QueryValues values = new QueryValues();
        Period period = period(values, from, to);
        if (!values.problems().isEmpty()) {
            return ApiProblems.validation(values.problems());
        }
        Map<AuditEventType, Long> counts = queries.count(EVENTS, period.from(), period.to());
        return ResponseEntity.ok(new Summary(period.from(), period.to(),
                counts.get(AuditEventType.MCP_ACCESS_DENIED), counts.get(AuditEventType.AGENT_LIMIT_REACHED),
                counts.get(AuditEventType.AGENT_SUSPENDED),
                queries.countByAgent(AuditEventType.MCP_ACCESS_DENIED, period.from(), period.to(), TOP_AGENTS)));
    }

    @GetMapping("/admin/api/security/events")
    @RequiresPermission(Permission.AUDIT_READ)
    ResponseEntity<?> events(@RequestParam(defaultValue = "") String from,
            @RequestParam(defaultValue = "") String to, @RequestParam(defaultValue = "") String type,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "" + AuditQueries.DEFAULT_PAGE_SIZE) int size) {
        QueryValues values = new QueryValues();
        Period period = period(values, from, to);
        Optional<AuditEventType> one = AuditEventType.of(type).filter(EVENTS::contains);
        if (!type.isEmpty() && one.isEmpty()) {
            values.problems().put("type", "Not an event of this page");
        }
        if (!values.problems().isEmpty()) {
            return ApiProblems.validation(values.problems());
        }
        AuditQueries.Page found = queries.search(
                new Filter(null, one.map(Set::of).orElse(EVENTS), null, null, period.from(), period.to(), null),
                page, size);
        return ResponseEntity.ok(new PageView<Row>(found.items(), found.page(), found.size(), found.total()));
    }

    private Period period(QueryValues values, String from, String to) {
        Instant until = Optional.ofNullable(values.instant(to, "to")).orElseGet(clock::instant);
        Instant since = Optional.ofNullable(values.instant(from, "from"))
                .orElseGet(() -> clock.instant().minus(Duration.ofDays(1)));
        if (values.problems().isEmpty()) {
            if (since.isAfter(until)) {
                values.problems().put("to", "Must not be before \"from\"");
            } else if (Duration.between(since, until).compareTo(LONGEST) > 0) {
                values.problems().put("from", "Choose at most " + MAX_DAYS + " days");
            }
        }
        return new Period(since, until);
    }

    private record Period(Instant from, Instant to) {
    }

    /**
     * @param refusedCalls  tool calls that were refused, by AgentPass or by the API itself
     * @param limitsReached how often an agent passed its limit: once for each minute
     * @param suspensions   how often an agent was suspended
     * @param agents        the agents with the most refused calls, most first
     */
    record Summary(Instant from, Instant to, long refusedCalls, long limitsReached, long suspensions,
            List<AgentCount> agents) {
    }
}
