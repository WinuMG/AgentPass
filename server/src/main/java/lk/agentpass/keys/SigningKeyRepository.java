package lk.agentpass.keys;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Reads and writes {@link SigningKey} rows.
 */
public interface SigningKeyRepository extends JpaRepository<SigningKey, String> {

    Optional<SigningKey> findByStatus(String status);

    List<SigningKey> findByStatusInOrderByCreatedAtDesc(Collection<String> statuses);

    List<SigningKey> findAllByOrderByCreatedAtDesc();

    List<SigningKey> findByStatusAndRetiredAtBefore(String status, Instant cutoff);

    /**
     * The next key, locked until the transaction ends ({@code SELECT ... FOR UPDATE}). A second promote waits here,
     * then finds no next key, because the first one has made it active.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT k FROM SigningKey k WHERE k.status = 'next'")
    Optional<SigningKey> lockNext();

    /** Promote, part 1: the key that signs now stops signing. Must run before {@link #activate}. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE SigningKey k SET k.status = 'retired', k.retiredAt = :now WHERE k.status = 'active'")
    int retireActive(@Param("now") Instant now);

    /** Promote, part 2: the next key starts signing. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE SigningKey k SET k.status = 'active', k.activatedAt = :now"
            + " WHERE k.kid = :kid AND k.status = 'next'")
    int activate(@Param("kid") String kid, @Param("now") Instant now);
}
