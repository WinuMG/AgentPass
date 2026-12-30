package lk.agentpass.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** A database of version 1.0 (migrations up to V15) with accounts and agents in it, updated to the newest version. */
class UpdateFromVersion10Test {

    private static final String LAST_OF_VERSION_10 = "15";
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:16"));

    private static DriverManagerDataSource database;

    private JdbcTemplate jdbc;

    @BeforeAll
    static void start() {
        POSTGRES.start();
        database = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    @BeforeEach
    void version10() {
        Flyway.configure().dataSource(database).cleanDisabled(false).load().clean();
        Flyway.configure().dataSource(database).target(LAST_OF_VERSION_10).load().migrate();
        jdbc = new JdbcTemplate(database);
    }

    private static void update() {
        Flyway.configure().dataSource(database).load().migrate();
    }

    @Test
    void administratorsKeepTheirAccessAndNobodyElseGetsAny() {
        UUID admin = user("admin@example.com", true);
        user("kasun@example.com", false);

        update();

        assertThat(jdbc.queryForList("select user_id from user_roles where role = 'ADMIN'", UUID.class))
                .isEqualTo(List.of(admin));
        assertThat(jdbc.queryForObject("select count(*) from user_roles", Integer.class)).isEqualTo(1);
        // For version 1.0, should it be started again.
        assertThat(jdbc.queryForObject("select is_admin from users where id = ?", Boolean.class, admin)).isTrue();
    }

    @Test
    void everyAgentGetsANumberAndPaymentsAlwaysNeedAnApproval() {
        UUID owner = user("owner@example.com", false);
        agent("pays", owner, "{doctors:read,payments:write}", "{}");
        agent("asks", owner, "{medicine:order,payments:write}", "{medicine:order,payments:write}");
        agent("reads", owner, "{doctors:read}", "{}");

        update();

        assertThat(jdbc.queryForList("select client_id || ' ' || auth_generation || ' ' || risky_scopes::text"
                + " from agents order by client_id", String.class))
                .containsExactly("asks 1 {medicine:order,payments:write}", "pays 1 {payments:write}", "reads 1 {}");
        // Version 1.0, started again on this database, can still register one: it does not know the column.
        agent("later", owner, "{doctors:read}", "{}");
        assertThat(jdbc.queryForObject("select auth_generation from agents where client_id = 'later'", Long.class))
                .isEqualTo(1);
    }

    @Test
    void thereAreNoPoliciesAtFirstAndADeletedAgentTakesItsAssignmentsAway() {
        UUID owner = user("owner@example.com", false);
        agent("medibot", owner, "{doctors:read}", "{}");

        update();

        assertThat(jdbc.queryForObject("select count(*) from policies", Integer.class)).isZero();
        jdbc.update("insert into policies (name, type, config, created_by) values ('Hours', 'TIME_WINDOW', '{}', ?)",
                owner);
        jdbc.update("insert into agent_policies select p.id, a.id from policies p, agents a");
        // Version 1.0, started again on this database, can still delete the agent and its owner.
        jdbc.update("delete from clients where id = 'medibot'");
        jdbc.update("delete from users where id = ?", owner);
        assertThat(jdbc.queryForObject("select count(*) from agent_policies", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select applies_to_all from policies", Boolean.class)).isFalse();
    }

    @Test
    void noAgentHasALimitOfItsOwnAtFirstAndADeletedAgentTakesItAway() {
        UUID owner = user("owner@example.com", false);
        agent("medibot", owner, "{doctors:read}", "{}");

        update();

        assertThat(jdbc.queryForObject("select count(*) from agent_quotas", Integer.class)).isZero();
        jdbc.update("insert into agent_quotas (agent_id, per_minute_limit) select id, 10 from agents");
        assertThatThrownBy(() -> jdbc.update("update agent_quotas set per_minute_limit = 0"))
                .isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update("delete from clients where id = 'medibot'");
        assertThat(jdbc.queryForObject("select count(*) from agent_quotas", Integer.class)).isZero();
    }

    private void agent(String clientId, UUID owner, String allowed, String risky) {
        jdbc.update("insert into clients (id, name, type, allowed_scopes) values (?, ?, 'public', ?::text[])", clientId,
                clientId, allowed);
        jdbc.update("insert into agents (client_id, owner_user_id, name, allowed_scopes, risky_scopes, expires_at)"
                + " values (?, ?, ?, ?::text[], ?::text[], now() + interval '30 days')", clientId, owner, clientId,
                allowed, risky);
    }

    private UUID user(String email, boolean admin) {
        return jdbc.queryForObject("insert into users (email, is_admin) values (?, ?) returning id", UUID.class, email,
                admin);
    }
}
