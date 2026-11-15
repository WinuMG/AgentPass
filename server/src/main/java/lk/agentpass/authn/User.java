package lk.agentpass.authn;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * A person who can log in to AgentPass (table {@code users}, see {@code V1__init.sql}).
 *
 * <p>The password is only ever held as an Argon2id hash. {@link #toString()} deliberately prints the id only, so
 * neither the hash nor the email address can end up in a log line by accident.
 */
@Entity
@Table(name = "users")
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /** Always stored normalised, see {@link EmailAddress#normalize(String)}. */
    @Column(nullable = false, length = 320)
    private String email;

    /** Argon2id hash; {@code null} for passkey-only accounts. */
    @Column(name = "password_hash")
    private String passwordHash;

    @Column(name = "email_verified", nullable = false)
    private boolean emailVerified;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** May use the admin API (and console). Set by SQL; there is no endpoint that grants it. */
    @Column(name = "is_admin", nullable = false)
    private boolean admin;

    /** Switched off by an admin: no login of any kind, no tokens. */
    @Column(nullable = false)
    private boolean disabled;

    /** For JPA only. */
    protected User() {
    }

    private User(String email, String passwordHash) {
        this.email = email;
        this.passwordHash = passwordHash;
    }

    /**
     * Creates a new, not yet verified account that logs in with a password.
     *
     * @param normalizedEmail email already passed through {@link EmailAddress#normalize(String)}
     * @param passwordHash    Argon2id hash of the password, never the password itself
     */
    public static User withPassword(String normalizedEmail, String passwordHash) {
        return new User(normalizedEmail, passwordHash);
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public String getEmail() {
        return email;
    }

    /** The Argon2id hash, or {@code null} when the account has no password. */
    public String getPasswordHash() {
        return passwordHash;
    }

    public boolean isEmailVerified() {
        return emailVerified;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public boolean isAdmin() {
        return admin;
    }

    public boolean isDisabled() {
        return disabled;
    }

    /** For the admin service only: see {@code admin.AdminUserService}, which also ends the user's tokens. */
    public void setDisabled(boolean disabled) {
        this.disabled = disabled;
    }

    @Override
    public String toString() {
        return "User[id=" + id + "]";
    }
}
