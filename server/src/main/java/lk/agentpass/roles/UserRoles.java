package lk.agentpass.roles;

import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Which roles each account has (table {@code user_roles}). Always read from the database, never kept in a session or a
 * cache, so a role that is taken away stops working at the next request.
 */
@Component
public class UserRoles {

    private final JdbcTemplate jdbc;

    public UserRoles(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The account's roles; empty for a normal user. */
    public Set<Role> of(UUID userId) {
        Set<Role> roles = EnumSet.noneOf(Role.class);
        roles.addAll(jdbc.query("select role from user_roles where user_id = ?",
                (rs, row) -> Role.valueOf(rs.getString("role")), userId));
        return roles;
    }

    /** The roles of several accounts at once, for a list; an account without a role is not in the answer. */
    public Map<UUID, Set<Role>> of(Collection<UUID> userIds) {
        Map<UUID, Set<Role>> found = new HashMap<>();
        if (userIds.isEmpty()) {
            return found;
        }
        PreparedStatementSetter ids = statement -> statement.setArray(1,
                statement.getConnection().createArrayOf("uuid", userIds.toArray()));
        jdbc.query("select user_id, role from user_roles where user_id = any (?)", ids, rs -> {
            found.computeIfAbsent(rs.getObject("user_id", UUID.class), id -> EnumSet.noneOf(Role.class))
                    .add(Role.valueOf(rs.getString("role")));
        });
        return found;
    }

    /**
     * Gives the account exactly these roles. A role it keeps also keeps who gave it, and when. The caller has checked
     * that an administrator is left ({@link #lockAndCountActiveAdmins}).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void replace(UUID userId, Set<Role> roles, UUID grantedBy) {
        for (Role role : Role.values()) {
            if (roles.contains(role)) {
                jdbc.update("""
                        insert into user_roles (user_id, role, granted_by) values (?, ?, ?)
                        on conflict do nothing""", userId, role.name(), grantedBy);
            } else {
                jdbc.update("delete from user_roles where user_id = ? and role = ?", userId, role.name());
            }
        }
        // For version 1.0 only, should it be started again; nothing here reads it.
        jdbc.update("update users set is_admin = ? where id = ?", roles.contains(Role.ADMIN), userId);
    }

    /**
     * How many administrators can still log in. Their accounts stay locked until the transaction ends, so two
     * administrators removing each other at the same moment take turns.
     *
     * <p>Two statements on purpose. The first waits for the other transaction; only a new statement after it sees what
     * that transaction changed in {@code user_roles}. The locks are taken in id order, so they cannot deadlock.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int lockAndCountActiveAdmins() {
        List<UUID> locked = jdbc.queryForList("""
                select u.id from users u
                where u.id in (select user_id from user_roles where role = 'ADMIN')
                order by u.id for update of u""", UUID.class);
        if (locked.isEmpty()) {
            return 0;
        }
        Integer active = jdbc.queryForObject("""
                select count(*) from users u join user_roles r on r.user_id = u.id
                where r.role = 'ADMIN' and not u.disabled""", Integer.class);
        return active == null ? 0 : active;
    }
}
