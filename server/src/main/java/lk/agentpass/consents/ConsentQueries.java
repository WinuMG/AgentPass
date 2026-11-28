package lk.agentpass.consents;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lk.agentpass.agents.Agent;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.agents.AgentRepository;
import lk.agentpass.oauth.ScopeDescriptions;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads agent consents: a user's own (the Connected agents page) and everyone's (the admin console).
 */
@Service
public class ConsentQueries {

    public static final int MAX_PAGE_SIZE = 100;

    private final ConsentRepository consents;
    private final AgentRepository agents;
    private final AgentAccess access;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public ConsentQueries(ConsentRepository consents, AgentRepository agents, AgentAccess access, JdbcTemplate jdbc,
            Clock clock) {
        this.consents = consents;
        this.agents = agents;
        this.access = access;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** The user's consents in force now, newest first. */
    @Transactional(readOnly = true)
    public List<ConnectedAgent> connectedAgents(UUID userId) {
        List<Consent> active = consents.findActiveByUser(userId, clock.instant());
        Map<UUID, Agent> byId = agents.findAllById(active.stream().map(Consent::getAgentId).distinct().toList())
                .stream().collect(Collectors.toMap(Agent::getId, Function.identity()));
        List<ConnectedAgent> result = new ArrayList<>();
        for (Consent consent : active) {
            Agent agent = byId.get(consent.getAgentId());
            if (agent == null) {
                continue;
            }
            result.add(new ConnectedAgent(consent.getId(), agent.getName(), access.ownerEmail(agent),
                    scopes(consent.getScopes()), scopes(agent.getRiskyScopes()), consent.getCreatedAt(),
                    consent.getExpiresAt(), access.mayAct(agent)));
        }
        return result;
    }

    /**
     * Everyone's consents for the console, newest first.
     *
     * @param activeOnly only those in force now
     * @param search     part of the user's email, or empty
     */
    @Transactional(readOnly = true)
    public Page adminPage(boolean activeOnly, String search, int page, int size) {
        int pageSize = Math.clamp(size, 1, MAX_PAGE_SIZE);
        int pageNumber = Math.max(page, 0);
        Instant now = clock.instant();
        String where = " from consents c join users u on u.id = c.user_id join agents a on a.id = c.agent_id"
                + " where lower(u.email) like ? escape '\\'"
                + (activeOnly ? " and c.revoked_at is null and c.expires_at > ?" : "");
        String pattern = likePattern(search == null ? "" : search.strip());
        Object[] filter = activeOnly ? new Object[] {pattern, Timestamp.from(now)} : new Object[] {pattern};
        Long total = jdbc.queryForObject("select count(*)" + where, Long.class, filter);
        Object[] paged = Arrays.copyOf(filter, filter.length + 2);
        paged[filter.length] = pageSize;
        paged[filter.length + 1] = (long) pageNumber * pageSize;
        List<AdminConsent> items = jdbc.query("select c.id, c.user_id, u.email, c.agent_id, a.name, a.client_id,"
                + " c.scopes, c.created_at, c.expires_at, c.revoked_at" + where
                + " order by c.created_at desc limit ? offset ?", (rs, row) -> {
                    Instant revokedAt = instant(rs.getTimestamp("revoked_at"));
                    Instant expiresAt = instant(rs.getTimestamp("expires_at"));
                    String status = revokedAt != null ? "revoked" : expiresAt.isAfter(now) ? "active" : "expired";
                    return new AdminConsent(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class),
                            rs.getString("email"), rs.getObject("agent_id", UUID.class), rs.getString("name"),
                            rs.getString("client_id"), List.of((String[]) rs.getArray("scopes").getArray()),
                            instant(rs.getTimestamp("created_at")), expiresAt, revokedAt, status);
                }, paged);
        return new Page(items, pageNumber, pageSize, total == null ? 0 : total);
    }

    private static List<Scope> scopes(List<String> names) {
        return names.stream().map(name -> new Scope(name, ScopeDescriptions.describe(name))).toList();
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    /** {@code %text%} for LIKE, with the user's own {@code %}, {@code _} and {@code \} taken literally. */
    static String likePattern(String search) {
        String escaped = search.toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + escaped + "%";
    }

    /** A scope with its plain-word description. */
    public record Scope(String name, String description) {
    }

    /**
     * One agent that may act for the user now.
     *
     * @param riskyScopes what it still asks about each time
     * @param agentActive false while an admin has paused the agent
     */
    public record ConnectedAgent(UUID consentId, String agentName, String ownerEmail, List<Scope> scopes,
            List<Scope> riskyScopes, Instant grantedAt, Instant expiresAt, boolean agentActive) {
    }

    /**
     * One consent in the console.
     *
     * @param status {@code active}, {@code revoked} or {@code expired}
     */
    public record AdminConsent(UUID id, UUID userId, String userEmail, UUID agentId, String agentName,
            String agentClientId, List<String> scopes, Instant createdAt, Instant expiresAt, Instant revokedAt,
            String status) {
    }

    /** A page of consents. */
    public record Page(List<AdminConsent> items, int page, int size, long total) {
    }
}
