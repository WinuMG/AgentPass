package lk.agentpass.consents;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * "Kasun lets MediBot do these things for him until then" (table {@code consents}, FR-11). Never the agent's risky
 * scopes: those are approved one at a time.
 */
@Entity
@Table(name = "consents")
public class Consent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "agent_id", nullable = false, updatable = false)
    private UUID agentId;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false, updatable = false)
    private String[] scopes;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** For JPA only. */
    protected Consent() {
    }

    Consent(UUID userId, UUID agentId, List<String> scopes, Instant expiresAt, Instant createdAt) {
        this.userId = userId;
        this.agentId = agentId;
        this.scopes = scopes.toArray(String[]::new);
        this.expiresAt = expiresAt;
        this.createdAt = createdAt;
    }

    /** Ends the consent now; a consent revoked earlier keeps its first revocation time. */
    void revoke(Instant now) {
        if (revokedAt == null) {
            revokedAt = now;
        }
    }

    /** Whether this consent allows all of {@code wanted}. */
    public boolean covers(Collection<String> wanted) {
        return List.of(scopes).containsAll(wanted);
    }

    public UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public UUID getAgentId() {
        return agentId;
    }

    public List<String> getScopes() {
        return List.of(scopes);
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    @Override
    public String toString() {
        return "Consent[id=" + id + "]";
    }
}
