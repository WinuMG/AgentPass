package lk.agentpass.oauth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * An app registered with AgentPass (table {@code clients}). The id is the public {@code client_id}.
 *
 * <p>Only a SHA-256 hash of a confidential client's secret is stored, see {@link ClientSecrets}.
 */
@Entity
@Table(name = "clients")
@EntityListeners(ClientCacheEvictor.class)
public class Client {

    public static final String TYPE_PUBLIC = "public";
    public static final String TYPE_CONFIDENTIAL = "confidential";

    @Id
    @Column(length = 100)
    private String id;

    @Column(nullable = false, length = 200)
    private String name;

    @Column(nullable = false, length = 20)
    private String type;

    @Column(name = "secret_hash")
    private String secretHash;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "redirect_uris", nullable = false)
    private String[] redirectUris;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "allowed_scopes", nullable = false)
    private String[] allowedScopes;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "grant_types", nullable = false)
    private String[] grantTypes;

    /** Whether {@code /authorize} needs PKCE. Only a confidential client may be without it (V7 check). */
    @Column(name = "require_pkce", nullable = false)
    private boolean requirePkce = true;

    /** Registered itself through {@code POST /register} (V10): no admin checked it. */
    @Column(nullable = false, updatable = false)
    private boolean dynamic;

    /** Where a self-registration came from; {@code null} for admin-added apps. */
    @Column(name = "registered_ip", length = 45, updatable = false)
    private String registeredIp;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** For JPA only. */
    protected Client() {
    }

    private Client(String id, String name, String type, String secretHash, List<String> redirectUris,
            List<String> allowedScopes, List<String> grantTypes) {
        this.id = id;
        this.name = name;
        this.type = type;
        this.secretHash = secretHash;
        this.redirectUris = redirectUris.toArray(String[]::new);
        this.allowedScopes = allowedScopes.toArray(String[]::new);
        this.grantTypes = grantTypes.toArray(String[]::new);
    }

    /** A server-side app that can keep a secret; {@code secretHash} comes from {@link ClientSecrets#hash}. */
    public static Client confidential(String id, String name, String secretHash, List<String> redirectUris,
            List<String> allowedScopes, List<String> grantTypes) {
        return new Client(id, name, TYPE_CONFIDENTIAL, secretHash, redirectUris, allowedScopes, grantTypes);
    }

    /** A browser or mobile app that cannot keep a secret; it relies on PKCE alone. */
    public static Client publicClient(String id, String name, List<String> redirectUris, List<String> allowedScopes,
            List<String> grantTypes) {
        return new Client(id, name, TYPE_PUBLIC, null, redirectUris, allowedScopes, grantTypes);
    }

    /**
     * An app that registered itself (RFC 7591). It always needs PKCE, even when confidential.
     *
     * @param secretHash the secret's hash for a confidential app, {@code null} for a public one
     * @param ip         the address the registration came from
     */
    public static Client selfRegistered(String id, String name, String secretHash, List<String> redirectUris,
            List<String> allowedScopes, List<String> grantTypes, String ip) {
        Client client = new Client(id, name, secretHash == null ? TYPE_PUBLIC : TYPE_CONFIDENTIAL, secretHash,
                redirectUris, allowedScopes, grantTypes);
        client.dynamic = true;
        client.registeredIp = ip;
        return client;
    }

    @PrePersist
    void onCreate() {
        createdAt = Instant.now();
    }

    /** Changes what an admin may change: everything except the id and the type. */
    public void update(String newName, List<String> newRedirectUris, List<String> newScopes,
            List<String> newGrantTypes, boolean newRequirePkce) {
        name = newName;
        redirectUris = newRedirectUris.toArray(String[]::new);
        allowedScopes = newScopes.toArray(String[]::new);
        grantTypes = newGrantTypes.toArray(String[]::new);
        changeRequirePkce(newRequirePkce);
    }

    /**
     * Turns "Require PKCE" on or off.
     *
     * @throws IllegalArgumentException when turning it off for a public client (PKCE is all it has) or a
     *         self-registered one
     */
    public void changeRequirePkce(boolean required) {
        if (!required && !isConfidential()) {
            throw new IllegalArgumentException("A public client always needs PKCE");
        }
        if (!required && dynamic) {
            throw new IllegalArgumentException("A self-registered app always needs PKCE");
        }
        requirePkce = required;
    }

    /** A new secret for a confidential client; the old one stops working at once. */
    public void replaceSecretHash(String newSecretHash) {
        if (!isConfidential()) {
            throw new IllegalStateException("A public client has no secret");
        }
        secretHash = newSecretHash;
    }

    /**
     * Copies name, type, secret, redirect URIs, scopes, grant types and "Require PKCE" from {@code wanted}.
     *
     * @return whether anything changed
     */
    public boolean updateFrom(Client wanted) {
        boolean same = name.equals(wanted.name)
                && type.equals(wanted.type)
                && Objects.equals(secretHash, wanted.secretHash)
                && Arrays.equals(redirectUris, wanted.redirectUris)
                && Arrays.equals(allowedScopes, wanted.allowedScopes)
                && Arrays.equals(grantTypes, wanted.grantTypes)
                && requirePkce == wanted.requirePkce;
        if (same) {
            return false;
        }
        name = wanted.name;
        type = wanted.type;
        secretHash = wanted.secretHash;
        redirectUris = wanted.redirectUris.clone();
        allowedScopes = wanted.allowedScopes.clone();
        grantTypes = wanted.grantTypes.clone();
        requirePkce = wanted.requirePkce;
        return true;
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public boolean isConfidential() {
        return TYPE_CONFIDENTIAL.equals(type);
    }

    /** SHA-256 hash of the secret, or {@code null} for a public client. */
    public String getSecretHash() {
        return secretHash;
    }

    public List<String> getRedirectUris() {
        return List.of(redirectUris);
    }

    public List<String> getAllowedScopes() {
        return List.of(allowedScopes);
    }

    public List<String> getGrantTypes() {
        return List.of(grantTypes);
    }

    /** Whether {@code /authorize} needs a PKCE challenge; always true for a public client. */
    public boolean requiresPkce() {
        return requirePkce;
    }

    /** Registered itself through {@code POST /register}: no admin checked who made it. */
    public boolean isDynamic() {
        return dynamic;
    }

    public String getRegisteredIp() {
        return registeredIp;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    @Override
    public String toString() {
        return "Client[id=" + id + "]";
    }
}
