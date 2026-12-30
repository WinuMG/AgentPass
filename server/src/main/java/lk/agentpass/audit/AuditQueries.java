package lk.agentpass.audit;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Searches the audit log for the console (FR-15): newest first, with the user's email and the agent's name next
 * to their ids (empty after the account or agent was deleted; the row itself stays).
 */
@Service
public class AuditQueries {

    public static final int DEFAULT_PAGE_SIZE = 50;
    public static final int MAX_PAGE_SIZE = 100;

    private static final TypeReference<Map<String, Object>> DETAILS = new TypeReference<>() {
    };

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    public AuditQueries(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Filters that are {@code null} are not applied.
     *
     * @param id    one row
     * @param types any of these events; empty for all
     * @param from the earliest time, inclusive
     * @param to   the latest time, inclusive
     */
    public record Filter(Long id, Set<AuditEventType> types, UUID userId, UUID agentId, Instant from, Instant to,
            AuditResult result) {
    }

    @Transactional(readOnly = true)
    public Page search(Filter filter, int page, int size) {
        int pageSize = Math.clamp(size, 1, MAX_PAGE_SIZE);
        int pageNumber = Math.max(page, 0);
        StringBuilder where = new StringBuilder(" where true");
        List<Object> params = new ArrayList<>();
        if (filter.id() != null) {
            where.append(" and e.id = ?");
            params.add(filter.id());
        }
        if (!filter.types().isEmpty()) {
            where.append(" and e.event_type = any (?)");
            params.add(names(filter.types()));
        }
        if (filter.userId() != null) {
            where.append(" and e.user_id = ?");
            params.add(filter.userId());
        }
        if (filter.agentId() != null) {
            where.append(" and e.agent_id = ?");
            params.add(filter.agentId());
        }
        if (filter.from() != null) {
            where.append(" and e.time >= ?");
            params.add(Timestamp.from(filter.from()));
        }
        if (filter.to() != null) {
            where.append(" and e.time <= ?");
            params.add(Timestamp.from(filter.to()));
        }
        if (filter.result() != null) {
            where.append(" and e.result = ?");
            params.add(filter.result().value());
        }
        Long total = jdbc.queryForObject("select count(*) from audit_events e" + where, Long.class,
                params.toArray());
        List<Object> paged = new ArrayList<>(params);
        paged.add(pageSize);
        paged.add((long) pageNumber * pageSize);
        List<Row> rows = jdbc.query("""
                select e.id, e.time, e.event_type, e.user_id, u.email, e.agent_id, a.name as agent_name, e.client_id,
                       e.scopes, host(e.ip) as ip, e.result, e.details::text as details,
                       e.correlation_id
                from audit_events e
                left join users u on u.id = e.user_id
                left join agents a on a.id = e.agent_id""" + where
                + " order by e.time desc, e.id desc limit ? offset ?", (rs, number) -> row(rs), paged.toArray());
        return new Page(rows, pageNumber, pageSize, total == null ? 0 : total);
    }

    /** How many rows there are of each of these events in a period, both ends inclusive; 0 when there is none. */
    @Transactional(readOnly = true)
    public Map<AuditEventType, Long> count(Set<AuditEventType> types, Instant from, Instant to) {
        Map<AuditEventType, Long> counts = new EnumMap<>(AuditEventType.class);
        types.forEach(type -> counts.put(type, 0L));
        jdbc.query("""
                select event_type, count(*) from audit_events
                where event_type = any (?) and time >= ? and time <= ? group by event_type""",
                rs -> {
                    counts.put(AuditEventType.of(rs.getString(1)).orElseThrow(), rs.getLong(2));
                }, names(types), Timestamp.from(from), Timestamp.from(to));
        return counts;
    }

    /** The agents with the most rows of this event in a period, most first. */
    @Transactional(readOnly = true)
    public List<AgentCount> countByAgent(AuditEventType type, Instant from, Instant to, int limit) {
        return jdbc.query("""
                select e.agent_id, a.name, count(*) from audit_events e left join agents a on a.id = e.agent_id
                where e.event_type = ? and e.time >= ? and e.time <= ? and e.agent_id is not null
                group by e.agent_id, a.name order by count(*) desc, e.agent_id limit ?""",
                (rs, row) -> new AgentCount(rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3)),
                type.eventType(), Timestamp.from(from), Timestamp.from(to), limit);
    }

    private static String[] names(Set<AuditEventType> types) {
        return types.stream().map(AuditEventType::eventType).toArray(String[]::new);
    }

    private Row row(ResultSet rs) throws SQLException {
        Array scopes = rs.getArray("scopes");
        String details = rs.getString("details");
        return new Row(rs.getLong("id"), rs.getTimestamp("time").toInstant(), rs.getString("event_type"),
                rs.getObject("user_id", UUID.class), rs.getString("email"), rs.getObject("agent_id", UUID.class),
                rs.getString("agent_name"), rs.getString("client_id"),
                scopes == null ? List.of() : List.of((String[]) scopes.getArray()), rs.getString("ip"),
                rs.getString("result"), details == null ? Map.of() : json.readValue(details, DETAILS),
                rs.getObject("correlation_id", UUID.class));
    }

    /**
     * One event as the console shows it.
     *
     * @param userEmail {@code null} when there is no user or the account was deleted
     * @param agentName {@code null} when there is no agent or it was deleted
     * @param correlationId the request that wrote it, as in its log lines; {@code null} for scheduled jobs and old rows
     */
    public record Row(long id, Instant time, String type, UUID userId, String userEmail, UUID agentId,
            String agentName, String clientId, List<String> scopes, String ip, String result,
            Map<String, Object> details, UUID correlationId) {
    }

    /** @param agentName {@code null} when the agent was deleted */
    public record AgentCount(UUID agentId, String agentName, long count) {
    }

    /** A page of events, newest first. */
    public record Page(List<Row> items, int page, int size, long total) {
    }
}
