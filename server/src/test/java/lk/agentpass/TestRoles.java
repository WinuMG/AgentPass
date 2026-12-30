package lk.agentpass;

import java.util.UUID;
import lk.agentpass.roles.Role;
import org.springframework.jdbc.core.JdbcTemplate;

/** Gives test accounts console roles, the way the first administrator gets theirs: with SQL. */
public final class TestRoles {

    private TestRoles() {
    }

    public static void makeAdmin(JdbcTemplate jdbc, UUID userId) {
        give(jdbc, userId, Role.ADMIN);
    }

    public static void give(JdbcTemplate jdbc, UUID userId, Role role) {
        jdbc.update("insert into user_roles (user_id, role) values (?, ?)", userId, role.name());
    }

    public static void takeAll(JdbcTemplate jdbc, UUID userId) {
        jdbc.update("delete from user_roles where user_id = ?", userId);
    }
}
