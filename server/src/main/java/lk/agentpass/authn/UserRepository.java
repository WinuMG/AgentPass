package lk.agentpass.authn;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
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

    /** True when the account exists and is not disabled. */
    boolean existsByIdAndDisabledFalse(UUID id);

    /**
     * Accounts whose email contains the text, for the admin console.
     *
     * @param pattern a LIKE pattern, already lower-case, with {@code %}, {@code _} and {@code \} escaped by {@code \}
     */
    @Query("select u from User u where lower(u.email) like :pattern escape '\\'")
    Page<User> searchByEmail(@Param("pattern") String pattern, Pageable pageable);

    /**
     * The admins who can still log in, locked until the transaction ends. Two admins removing each other at the same
     * moment then take turns, and the second one sees what the first did. Always in id order, so they cannot deadlock.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.admin = true and u.disabled = false order by u.id")
    List<User> lockActiveAdmins();
}
