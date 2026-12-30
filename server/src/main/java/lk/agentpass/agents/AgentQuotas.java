package lk.agentpass.agents;

import java.util.Map;
import java.util.UUID;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditService;
import lk.agentpass.authn.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The limit of each agent (table {@code agent_quotas}, ADR 0009): the default of the settings until an administrator
 * chooses another one. Read for every tool call and never kept in memory, so a change counts for the very next call.
 */
@Service
public class AgentQuotas {

    private static final Logger LOG = LoggerFactory.getLogger(AgentQuotas.class);

    /** What happened to a change. */
    public enum Outcome {
        DONE, NOT_FOUND,
        /** Somebody else changed the limit since it was read. */
        OUTDATED
    }

    private final JdbcTemplate jdbc;
    private final AgentRepository agents;
    private final AuditService audit;
    private final AgentQuota standard;

    public AgentQuotas(JdbcTemplate jdbc, AgentRepository agents, AuditService audit,
            @Value("${agentpass.agent-calls-per-minute}") int perMinute) {
        if (!AgentQuota.isValid(perMinute)) {
            throw new IllegalArgumentException("agentpass.agent-calls-per-minute must be " + AgentQuota.MIN + " to "
                    + AgentQuota.MAX + ", but is " + perMinute);
        }
        this.jdbc = jdbc;
        this.agents = agents;
        this.audit = audit;
        this.standard = new AgentQuota(true, perMinute, 0);
    }

    /** The limit in force for this agent now. */
    public AgentQuota of(UUID agentId) {
        return jdbc.query("select enabled, per_minute_limit, version from agent_quotas where agent_id = ?",
                (rs, row) -> new AgentQuota(rs.getBoolean(1), rs.getInt(2), rs.getLong(3)), agentId)
                .stream().findFirst().orElse(standard);
    }

    /**
     * Saves another limit and its audit row together.
     *
     * @param version the version the admin saw; when it is no longer the newest, nothing changes
     * @throws IllegalArgumentException when the limit is not between {@link AgentQuota#MIN} and {@link AgentQuota#MAX}
     */
    @Transactional
    public Outcome change(User admin, UUID agentId, boolean enabled, int perMinute, long version, String ip) {
        if (!AgentQuota.isValid(perMinute)) {
            throw new IllegalArgumentException("Not a valid limit: " + perMinute);
        }
        // The agent's row is locked, not the limit's: that one does not exist before the first change.
        Agent agent = agents.findByIdForUpdate(agentId).orElse(null);
        if (agent == null) {
            return Outcome.NOT_FOUND;
        }
        AgentQuota before = of(agentId);
        if (before.version() != version) {
            return Outcome.OUTDATED;
        }
        jdbc.update("""
                insert into agent_quotas (agent_id, enabled, per_minute_limit, version) values (?, ?, ?, 1)
                on conflict (agent_id) do update set enabled = excluded.enabled,
                    per_minute_limit = excluded.per_minute_limit, version = agent_quotas.version + 1,
                    updated_at = now()""", agentId, enabled, perMinute);
        audit.record(AuditEvent.of(AuditEventType.AGENT_LIMIT_CHANGED).withUser(admin.getId()).withIp(ip)
                .withAgent(agentId, agent.getClientId())
                .withDetails(Map.of("before", content(before), "after", content(of(agentId)))));
        LOG.info("Admin {} changed the limit of agent {}", admin.getId(), agentId);
        return Outcome.DONE;
    }

    private static Map<String, Object> content(AgentQuota quota) {
        return Map.of("enabled", quota.enabled(), "per_minute", quota.perMinute());
    }
}
