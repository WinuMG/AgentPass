package lk.agentpass.agents;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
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
 * An AI agent such as MediBot (table {@code agents}, FR-10): who owns it, what it may ever do, which of those
 * actions are risky (the user approves each one), and when its permission ends. Every agent is also a confidential
 * {@link lk.agentpass.oauth.Client}, so it can prove who it is.
 */
@Entity
@Table(name = "agents")
@EntityListeners(AgentCacheEvictor.class)
public class Agent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "client_id", nullable = false, unique = true, updatable = false, length = 100)
    private String clientId;

    @Column(name = "owner_user_id", nullable = false, updatable = false)
    private UUID ownerUserId;

    @Column(nullable = false, length = 200)
    private String name;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "allowed_scopes", nullable = false)
    private String[] allowedScopes;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "risky_scopes", nullable = false)
    private String[] riskyScopes;

    /** The APIs a delegated token may be addressed to ({@code aud}, Token Exchange). */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "allowed_resources", nullable = false)
    private String[] allowedResources = new String[0];

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Convert(converter = AgentStatus.Column.class)
    @Column(nullable = false, length = 20)
    private AgentStatus status;

    /** Goes into every token and approval of this agent; suspending adds 1, so the older ones never work again. */
    @Column(name = "auth_generation", nullable = false)
    private long authGeneration = 1;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** For JPA only. */
    protected Agent() {
    }

    Agent(String clientId, UUID ownerUserId, String name, List<String> allowedScopes, List<String> riskyScopes,
            Instant expiresAt, Instant createdAt) {
        this.clientId = clientId;
        this.ownerUserId = ownerUserId;
        this.name = name;
        this.allowedScopes = allowedScopes.toArray(String[]::new);
        this.riskyScopes = riskyScopes.toArray(String[]::new);
        this.expiresAt = expiresAt;
        this.status = AgentStatus.ACTIVE;
        this.createdAt = createdAt;
    }

    /**
     * Whether the agent may act at {@code now}: active and not past its end date. The one rule every check uses
     * (client authentication, {@code /authorize}, consent, {@code /introspect}, {@code /userinfo}).
     */
    public boolean isUsable(Instant now) {
        return status == AgentStatus.ACTIVE && expiresAt.isAfter(now);
    }

    /** {@code active}, {@code suspended}, {@code revoked} or {@code expired}, for people. */
    public String statusAt(Instant now) {
        if (status == AgentStatus.ACTIVE && !expiresAt.isAfter(now)) {
            return "expired";
        }
        return status.value();
    }

    /** Stops the agent. What was made for it until now stays dead, also after {@link #activate}. */
    void suspend() {
        status = AgentStatus.SUSPENDED;
        authGeneration++;
    }

    /** Lets the agent act again, with new tokens only. */
    void activate() {
        status = AgentStatus.ACTIVE;
    }

    void allowResources(List<String> resources) {
        allowedResources = resources.toArray(String[]::new);
    }

    /** Whether a delegated token may be addressed to this API (exact match, no normalising). */
    public boolean allowsResource(String resource) {
        return List.of(allowedResources).contains(resource);
    }

    public UUID getId() {
        return id;
    }

    public String getClientId() {
        return clientId;
    }

    public UUID getOwnerUserId() {
        return ownerUserId;
    }

    public String getName() {
        return name;
    }

    public List<String> getAllowedScopes() {
        return List.of(allowedScopes);
    }

    public List<String> getRiskyScopes() {
        return List.of(riskyScopes);
    }

    public List<String> getAllowedResources() {
        return List.of(allowedResources);
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public AgentStatus getStatus() {
        return status;
    }

    /** The number a token or approval must carry to be good now (ADR 0008). */
    public long getAuthGeneration() {
        return authGeneration;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    @Override
    public String toString() {
        return "Agent[id=" + id + ", client=" + clientId + "]";
    }
}
