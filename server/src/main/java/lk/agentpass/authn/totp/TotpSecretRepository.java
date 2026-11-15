package lk.agentpass.authn.totp;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Reads and writes {@link TotpSecret} rows.
 */
public interface TotpSecretRepository extends JpaRepository<TotpSecret, UUID> {

    /**
     * The row, locked until the transaction ends: two requests with the same code are checked one after the other,
     * so the second one sees the step the first one used.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from TotpSecret t where t.userId = :userId")
    Optional<TotpSecret> findForUpdate(@Param("userId") UUID userId);

    boolean existsByUserIdAndEnabledTrue(UUID userId);
}
