package lk.agentpass.authn.totp;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.domain.Persistable;

/**
 * A user's two-step login secret (table {@code totp_secrets}, FR-08), stored only encrypted by
 * {@link lk.agentpass.keys.SecretBox}. {@link #toString()} shows the user only.
 */
@Entity
@Table(name = "totp_secrets")
public class TotpSecret implements Persistable<UUID> {

    @Id
    @Column(name = "user_id")
    private UUID userId;

    @Column(name = "secret_encrypted", nullable = false)
    private byte[] secretEncrypted;

    @Column(nullable = false)
    private boolean enabled;

    /** The time step (Unix seconds / 30) of the last accepted code; only later steps are accepted. */
    @Column(name = "last_used_step", nullable = false)
    private long lastUsedStep;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /**
     * A new row is always INSERTed, never merged into an existing one: two parallel confirms for one user then
     * collide on the primary key instead of one silently replacing the other's secret.
     */
    @Transient
    private boolean newRow;

    /** For JPA only. */
    protected TotpSecret() {
    }

    TotpSecret(UUID userId, byte[] secretEncrypted, long lastUsedStep, Instant createdAt) {
        this.userId = userId;
        this.secretEncrypted = secretEncrypted.clone();
        this.enabled = true;
        this.lastUsedStep = lastUsedStep;
        this.createdAt = createdAt;
        this.newRow = true;
    }

    @PostLoad
    @PostPersist
    void markStored() {
        newRow = false;
    }

    @Override
    public UUID getId() {
        return userId;
    }

    @Override
    public boolean isNew() {
        return newRow;
    }

    void useStep(long step) {
        lastUsedStep = step;
    }

    public UUID getUserId() {
        return userId;
    }

    byte[] getSecretEncrypted() {
        return secretEncrypted.clone();
    }

    public boolean isEnabled() {
        return enabled;
    }

    public long getLastUsedStep() {
        return lastUsedStep;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    @Override
    public String toString() {
        return "TotpSecret[user=" + userId + "]";
    }
}
