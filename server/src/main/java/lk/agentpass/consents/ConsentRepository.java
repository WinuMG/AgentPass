package lk.agentpass.consents;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface ConsentRepository extends JpaRepository<Consent, UUID> {

    /** The consent in force now: not revoked and not expired. At most one is open (V8 unique index). */
    @Query("""
            select c from Consent c
            where c.userId = :userId and c.agentId = :agentId and c.revokedAt is null and c.expiresAt > :now""")
    Optional<Consent> findActive(UUID userId, UUID agentId, Instant now);

    /** Closes every open consent of this user for this agent (expired ones too, so the unique index stays free). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Consent c set c.revokedAt = :now
            where c.userId = :userId and c.agentId = :agentId and c.revokedAt is null""")
    int revokeOpen(UUID userId, UUID agentId, Instant now);

    List<Consent> findByUserIdAndAgentId(UUID userId, UUID agentId);

    /** The not-revoked consents of this user for this agent (expired ones included). */
    @Query("select c from Consent c where c.userId = :userId and c.agentId = :agentId and c.revokedAt is null")
    List<Consent> findOpen(UUID userId, UUID agentId);

    /** Every not-revoked consent users gave this agent. */
    @Query("select c from Consent c where c.agentId = :agentId and c.revokedAt is null")
    List<Consent> findOpenByAgent(UUID agentId);

    /** A user's consents in force now, newest first (the Connected agents page). */
    @Query("select c from Consent c where c.userId = :userId and c.revokedAt is null and c.expiresAt > :now"
            + " order by c.createdAt desc")
    List<Consent> findActiveByUser(UUID userId, Instant now);
}
