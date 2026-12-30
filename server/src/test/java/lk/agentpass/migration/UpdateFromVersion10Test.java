package lk.agentpass.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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

    private UUID user(String email, boolean admin) {
        return jdbc.queryForObject("insert into users (email, is_admin) values (?, ?) returning id", UUID.class, email,
                admin);
    }
}
