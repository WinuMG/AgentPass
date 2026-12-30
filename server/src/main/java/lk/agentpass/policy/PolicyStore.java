package lk.agentpass.policy;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.policy.Policy.Subject;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * The tables {@code policies} and {@code agent_policies}. Read for every tool call and never kept in memory, so a
 * change counts for the very next call. Retired policies stay in the table but are not found here.
 */
@Component
class PolicyStore {

    private static final String SELECT = """
            select p.id, p.name, p.type, p.config::text as config, p.applies_to_all, p.enabled, p.version,
                   p.created_at, p.updated_at
            from policies p where p.retired_at is null""";

    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    PolicyStore(JdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** The policies in force for this agent now. */
    List<AppliedPolicy> inForceFor(UUID agentId) {
        return forAgent(agentId, " and p.enabled").stream()
                .map(policy -> new AppliedPolicy(policy.id(), policy.name(), policy.type(), policy.rule())).toList();
    }

    /** The policies for this agent, also the switched off ones; without the other agents they are for. */
    List<Policy> forAgent(UUID agentId) {
        return forAgent(agentId, "");
    }

    private List<Policy> forAgent(UUID agentId, String more) {
        return jdbc.query(SELECT + more + """
                 and (p.applies_to_all or exists
                    (select 1 from agent_policies a where a.policy_id = p.id and a.agent_id = ?))
                order by p.created_at, p.id""", (rs, row) -> policy(rs), agentId);
    }

    /** Every policy, newest first. */
    List<Policy> all() {
        return withAgents(jdbc.query(SELECT + " order by p.created_at desc, p.id",
                (rs, row) -> policy(rs)));
    }

    Optional<Policy> find(UUID id) {
        return one(id, "");
    }

    /** The policy, locked until the transaction ends: two changes of one policy take turns. */
    @Transactional(propagation = Propagation.MANDATORY)
    Optional<Policy> findForUpdate(UUID id) {
        return one(id, " for update of p");
    }

    private Optional<Policy> one(UUID id, String lock) {
        return withAgents(jdbc.query(SELECT + " and p.id = ?" + lock, (rs, row) -> policy(rs), id))
                .stream().findFirst();
    }

    /** Saves a new policy that has been checked. */
    @Transactional(propagation = Propagation.MANDATORY)
    UUID insert(PolicyDraft policy, UUID createdBy) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into policies (id, name, type, config, applies_to_all, enabled, created_by)
                values (?, ?, ?, cast(? as jsonb), ?, ?, ?)""", id, policy.name().strip(), policy.type(),
                json.writeValueAsString(policy.config()), policy.appliesToAll(), policy.enabled(), createdBy);
        setAgents(id, policy.agentIds());
        return id;
    }

    /** Saves a change that has been checked. A policy keeps its type for good. */
    @Transactional(propagation = Propagation.MANDATORY)
    void update(UUID id, PolicyDraft policy) {
        jdbc.update("""
                update policies set name = ?, config = cast(? as jsonb), applies_to_all = ?, enabled = ?,
                       version = version + 1, updated_at = now()
                where id = ?""", policy.name().strip(), json.writeValueAsString(policy.config()),
                policy.appliesToAll(), policy.enabled(), id);
        setAgents(id, policy.agentIds());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    void retire(UUID id) {
        jdbc.update("update policies set retired_at = now(), version = version + 1 where id = ?", id);
    }

    private void setAgents(UUID id, List<UUID> agentIds) {
        jdbc.update("delete from agent_policies where policy_id = ?", id);
        jdbc.update("""
                insert into agent_policies (policy_id, agent_id)
                select ?, a.id from agents a where a.id = any (?)""", statement -> {
            statement.setObject(1, id);
            setIds(statement, 2, agentIds);
        });
    }

    /** Which of these agents exist. */
    List<UUID> existingAgents(List<UUID> agentIds) {
        PreparedStatementSetter ids = statement -> setIds(statement, 1, agentIds);
        return jdbc.query("select id from agents where id = any (?)", ids,
                (rs, row) -> rs.getObject("id", UUID.class));
    }

    private List<Policy> withAgents(List<Policy> policies) {
        if (policies.isEmpty()) {
            return policies;
        }
        PreparedStatementSetter ids = statement -> setIds(statement, 1, policies.stream().map(Policy::id).toList());
        Map<UUID, List<Subject>> agents = new HashMap<>();
        jdbc.query("""
                select ap.policy_id, a.id, a.name from agent_policies ap join agents a on a.id = ap.agent_id
                where ap.policy_id = any (?) order by a.name, a.id""", ids, rs -> {
            agents.computeIfAbsent(rs.getObject("policy_id", UUID.class), id -> new ArrayList<>())
                    .add(new Subject(rs.getObject("id", UUID.class), rs.getString("name")));
        });
        return policies.stream().map(policy -> policy.withAgents(agents.getOrDefault(policy.id(), List.of()))).toList();
    }

    private Policy policy(ResultSet rs) throws SQLException {
        return new Policy(rs.getObject("id", UUID.class), rs.getString("name"),
                PolicyType.valueOf(rs.getString("type")), json.readTree(rs.getString("config")),
                rs.getBoolean("applies_to_all"), List.of(), rs.getBoolean("enabled"), rs.getLong("version"),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant());
    }

    private static void setIds(PreparedStatement statement, int index, Collection<UUID> ids) throws SQLException {
        statement.setArray(index, statement.getConnection().createArrayOf("uuid", ids.toArray()));
    }
}
