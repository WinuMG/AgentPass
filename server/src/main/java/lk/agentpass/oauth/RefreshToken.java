package lk.agentpass.oauth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * One link in a refresh token chain (table {@code refresh_tokens}). Only the SHA-256 hash of the token is stored.
 *
 * <p>All tokens from one login share a {@code family_id}; each rotation adds a row pointing to its parent. A row
 * is {@code used} once it was swapped for the next one, and {@code revoked} when its family was cancelled.
 */
@Entity
@Table(name = "refresh_tokens")
public class RefreshToken {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /** Lower-case hex SHA-256 of the token ({@link ClientSecrets#hash}); the column is {@code CHAR(64)}. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "token_hash", nullable = false, length = 64)
    private String tokenHash;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "client_id", nullable = false, length = 100)
    private String clientId;

    @Column(name = "family_id", nullable = false)
    private UUID familyId;

    @Column(name = "parent_id")
    private UUID parentId;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false)
    private String[] scopes;

    @Column(name = "auth_time", nullable = false)
    private Instant authTime;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "used_at")
    private Instant usedAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    /** The API every access token of this family is for (RFC 8707, V11), or {@code null} for the app itself. */
    @Column(updatable = false)
    private String resource;

    /** The access token issued with this row (V12): its {@code jti}, deny-listed when the family is revoked. */
    @Column(name = "access_token_jti", length = 36, updatable = false)
    private String accessTokenJti;

    @Column(name = "access_token_expires_at", updatable = false)
    private Instant accessTokenExpiresAt;

    /** For JPA only. */
    protected RefreshToken() {
    }

    private RefreshToken(String tokenHash, UUID userId, String clientId, UUID familyId, UUID parentId,
            List<String> scopes, Instant authTime, Instant createdAt, Instant expiresAt, String resource) {
        this.tokenHash = tokenHash;
        this.userId = userId;
        this.clientId = clientId;
        this.familyId = familyId;
        this.parentId = parentId;
        this.scopes = scopes.toArray(String[]::new);
        this.authTime = authTime;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
        this.resource = resource;
    }

    /** The first token of a new family, issued at login. */
    static RefreshToken firstOfFamily(String tokenHash, UUID userId, String clientId, List<String> scopes,
            Instant authTime, Instant now, Instant expiresAt) {
        return firstOfFamily(tokenHash, userId, clientId, scopes, authTime, now, expiresAt, null);
    }

    /** The first token of a family whose access tokens are for one API ({@code resource}). */
    static RefreshToken firstOfFamily(String tokenHash, UUID userId, String clientId, List<String> scopes,
            Instant authTime, Instant now, Instant expiresAt, String resource) {
        return new RefreshToken(tokenHash, userId, clientId, UUID.randomUUID(), null, scopes, authTime, now,
                expiresAt, resource);
    }

    /**
     * The next token of this family: same user, client, login time, expiry and API; scopes are those still allowed.
     */
    RefreshToken next(String tokenHash, List<String> nextScopes, Instant now) {
        return new RefreshToken(tokenHash, userId, clientId, familyId, id, nextScopes, authTime, now, expiresAt,
                resource);
    }

    /**
     * Remembers the access token issued with this row, so revoking the family can stop it too. Set once, before the
     * row is saved.
     */
    RefreshToken withAccessToken(String jti, Instant expiresAt) {
        this.accessTokenJti = jti;
        this.accessTokenExpiresAt = expiresAt;
        return this;
    }

    /** The API this family's access tokens are for, or {@code null} for the app itself. */
    public String getResource() {
        return resource;
    }

    /** The {@code jti} of the access token issued with this row, or {@code null} (rows from before V12). */
    public String getAccessTokenJti() {
        return accessTokenJti;
    }

    public Instant getAccessTokenExpiresAt() {
        return accessTokenExpiresAt;
    }

    void markUsed(Instant now) {
        usedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public String getTokenHash() {
        return tokenHash;
    }

    public UUID getUserId() {
        return userId;
    }

    public String getClientId() {
        return clientId;
    }

    public UUID getFamilyId() {
        return familyId;
    }

    public UUID getParentId() {
        return parentId;
    }

    public List<String> getScopes() {
        return List.of(scopes);
    }

    public Instant getAuthTime() {
        return authTime;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUsedAt() {
        return usedAt;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    @Override
    public String toString() {
        return "RefreshToken[id=" + id + ", family=" + familyId + "]";
    }
}
