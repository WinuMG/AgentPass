package lk.agentpass.authn.passkey;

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
 * A passkey of one user (table {@code passkeys}, FR-07): only the public key is stored; the private key never
 * leaves the user's device. {@link #toString()} shows the ids only.
 */
@Entity
@Table(name = "passkeys")
public class Passkey {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "credential_id", nullable = false, unique = true)
    private byte[] credentialId;

    /** COSE-encoded public key. */
    @Column(name = "public_key", nullable = false)
    private byte[] publicKey;

    @Column(name = "sign_count", nullable = false)
    private long signCount;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "transports")
    private String[] transports;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(name = "aaguid")
    private UUID aaguid;

    @Column(name = "backup_eligible", nullable = false)
    private boolean backupEligible;

    @Column(name = "backup_state", nullable = false)
    private boolean backupState;

    @Column(name = "uv_initialized", nullable = false)
    private boolean uvInitialized;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "last_used_at")
    private Instant lastUsedAt;

    /** For JPA only. */
    protected Passkey() {
    }

    Passkey(UUID userId, byte[] credentialId, byte[] publicKey, long signCount, List<String> transports, String name,
            UUID aaguid, boolean backupEligible, boolean backupState, boolean uvInitialized, Instant createdAt) {
        this.userId = userId;
        this.credentialId = credentialId.clone();
        this.publicKey = publicKey.clone();
        this.signCount = signCount;
        this.transports = transports.toArray(String[]::new);
        this.name = name;
        this.aaguid = aaguid;
        this.backupEligible = backupEligible;
        this.backupState = backupState;
        this.uvInitialized = uvInitialized;
        this.createdAt = createdAt;
    }

    /** Records a successful login with this passkey. */
    void recordUse(long newSignCount, boolean newBackupState, Instant now) {
        signCount = newSignCount;
        backupState = newBackupState;
        lastUsedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public byte[] getCredentialId() {
        return credentialId.clone();
    }

    public byte[] getPublicKey() {
        return publicKey.clone();
    }

    public long getSignCount() {
        return signCount;
    }

    public List<String> getTransports() {
        return transports == null ? List.of() : List.of(transports);
    }

    public String getName() {
        return name;
    }

    public UUID getAaguid() {
        return aaguid;
    }

    public boolean isBackupEligible() {
        return backupEligible;
    }

    public boolean isBackupState() {
        return backupState;
    }

    public boolean isUvInitialized() {
        return uvInitialized;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getLastUsedAt() {
        return lastUsedAt;
    }

    @Override
    public String toString() {
        return "Passkey[id=" + id + ", user=" + userId + "]";
    }
}
