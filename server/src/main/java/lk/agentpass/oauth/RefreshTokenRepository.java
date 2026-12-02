package lk.agentpass.oauth;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Reads and writes {@link RefreshToken} rows.
 */
public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {

    /**
     * Finds a token by hash and locks its row until the transaction ends, so two requests with the same token are
     * handled one after the other: the second one sees what the first one did.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<RefreshToken> findByTokenHash(String tokenHash);

    /** Cancels every token of a family in one statement; returns how many rows changed. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update RefreshToken r set r.revokedAt = :now where r.familyId = :familyId and r.revokedAt is null")
    int revokeFamily(@Param("familyId") UUID familyId, @Param("now") Instant now);

    List<RefreshToken> findByFamilyIdOrderByCreatedAt(UUID familyId);

    /** Not-yet-revoked rows of a family whose access token may still be alive (see {@link RefreshFamilies}). */
    @Query("select r from RefreshToken r where r.familyId = :familyId and r.revokedAt is null"
            + " and r.accessTokenJti is not null and r.accessTokenExpiresAt > :now")
    List<RefreshToken> findLiveAccessTokensOfFamily(@Param("familyId") UUID familyId, @Param("now") Instant now);

    /** The same for every family of a user. */
    @Query("select r from RefreshToken r where r.userId = :userId and r.revokedAt is null"
            + " and r.accessTokenJti is not null and r.accessTokenExpiresAt > :now")
    List<RefreshToken> findLiveAccessTokensOfUser(@Param("userId") UUID userId, @Param("now") Instant now);

    /** The same for every family of a user at one client. */
    @Query("select r from RefreshToken r where r.userId = :userId and r.clientId = :clientId and r.revokedAt is null"
            + " and r.accessTokenJti is not null and r.accessTokenExpiresAt > :now")
    List<RefreshToken> findLiveAccessTokensOfUserAndClient(@Param("userId") UUID userId,
            @Param("clientId") String clientId, @Param("now") Instant now);

    /** Cancels every refresh token of a user (all apps, all logins), for example when an admin disables them. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update RefreshToken r set r.revokedAt = :now where r.userId = :userId and r.revokedAt is null")
    int revokeAllForUser(@Param("userId") UUID userId, @Param("now") Instant now);

    /** Ends every refresh token of this user at this client (a revoked agent consent). */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update RefreshToken r set r.revokedAt = :now"
            + " where r.userId = :userId and r.clientId = :clientId and r.revokedAt is null")
    int revokeAllForUserAndClient(@Param("userId") UUID userId, @Param("clientId") String clientId,
            @Param("now") Instant now);
}
