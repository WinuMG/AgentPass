package lk.agentpass.authn;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Reads and writes {@link User} rows.
 */
public interface UserRepository extends JpaRepository<User, UUID> {

    /**
     * Finds a user by email, ignoring letter case.
     *
     * <p>Written as {@code lower(...)} on purpose: it matches the {@code ux_users_email} index on
     * {@code lower(email)}. The derived query Spring would generate uses {@code upper(...)} and cannot use it.
     */
    @Query("select u from User u where lower(u.email) = lower(:email)")
    Optional<User> findByEmailIgnoreCase(@Param("email") String email);
}
