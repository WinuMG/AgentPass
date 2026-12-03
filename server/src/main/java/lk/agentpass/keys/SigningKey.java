package lk.agentpass.keys;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A token-signing key pair (table {@code signing_keys}). Life cycle: {@code next → active → retired}; only one key is
 * active at a time (unique index {@code ux_signing_keys_one_active}).
 *
 * <p>The private key is stored only encrypted by {@link SecretBox}; {@link #toString()} shows the kid only.
 */
@Entity
@Table(name = "signing_keys")
public class SigningKey {

    public static final String STATUS_NEXT = "next";
    public static final String STATUS_ACTIVE = "active";
    public static final String STATUS_RETIRED = "retired";

    @Id
    @Column(length = 64)
    private String kid;

    @Column(nullable = false, length = 16)
    private String algorithm;

    @Column(name = "private_key_encrypted", nullable = false)
    private byte[] privateKeyEncrypted;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "public_jwk", nullable = false)
    private String publicJwk;

    @Column(nullable = false, length = 10)
    private String status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "activated_at")
    private Instant activatedAt;

    @Column(name = "retired_at")
    private Instant retiredAt;

    /** For JPA only. */
    protected SigningKey() {
    }

    private SigningKey(String kid, String algorithm, byte[] privateKeyEncrypted, String publicJwk, String status,
            Instant createdAt, Instant activatedAt) {
        this.kid = kid;
        this.algorithm = algorithm;
        this.privateKeyEncrypted = privateKeyEncrypted;
        this.publicJwk = publicJwk;
        this.status = status;
        this.createdAt = createdAt;
        this.activatedAt = activatedAt;
    }

    /** A new key that signs from now on. */
    static SigningKey active(String kid, String algorithm, byte[] privateKeyEncrypted, String publicJwk,
            Instant now) {
        return new SigningKey(kid, algorithm, privateKeyEncrypted, publicJwk, STATUS_ACTIVE, now, now);
    }

    /** A new key that is published in {@code /jwks.json} but does not sign yet (key rotation, step 1). */
    static SigningKey next(String kid, String algorithm, byte[] privateKeyEncrypted, String publicJwk, Instant now) {
        return new SigningKey(kid, algorithm, privateKeyEncrypted, publicJwk, STATUS_NEXT, now, null);
    }

    /** The time comes from the shared {@code Clock} (so tests can age a key); this is only a fallback. */
    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    public String getKid() {
        return kid;
    }

    public String getAlgorithm() {
        return algorithm;
    }

    /** {@link SecretBox} output; opens only with context {@link KeyService#context(String)}. */
    public byte[] getPrivateKeyEncrypted() {
        return privateKeyEncrypted;
    }

    /** Public JWK JSON (no private part). */
    public String getPublicJwk() {
        return publicJwk;
    }

    public String getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getActivatedAt() {
        return activatedAt;
    }

    public Instant getRetiredAt() {
        return retiredAt;
    }

    @Override
    public String toString() {
        return "SigningKey[kid=" + kid + ", status=" + status + "]";
    }
}
