package lk.agentpass.audit;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Every event written to {@code audit_events} (FR-15), each with the only {@code details} keys it may carry. One fixed
 * list, so names never differ and a secret, token, password or code can never end up in the log by accident.
 */
public enum AuditEventType {

    // New accounts
    USER_REGISTERED("user.registered", Set.of()),
    /** Too many sign-up attempts from one address (ip), now blocked. */
    SIGNUP_RATE_LIMITED("user.signup_rate_limited", Set.of()),

    // Logging in
    LOGIN_SUCCESS("login.success", Set.of("method")),
    /** reason: bad_password, bad_code, disabled, unknown_account. Never the typed email or password. */
    LOGIN_FAILURE("login.failure", Set.of("method", "reason")),
    LOGIN_RATE_LIMITED("login.rate_limited", Set.of("method")),
    PASSKEY_REGISTERED("passkey.registered", Set.of("name")),
    PASSKEY_DELETED("passkey.deleted", Set.of("name")),
    TOTP_ENABLED("totp.enabled", Set.of()),
    /** reason, only on a failed or blocked attempt: bad_code or too_many_attempts. */
    TOTP_DISABLED("totp.disabled", Set.of("reason")),

    // Tokens
    TOKEN_ISSUED("token.issued", Set.of("grant_type", "request_id")),
    /** kind: refresh or access. */
    TOKEN_REVOKED("token.revoked", Set.of("kind")),
    REFRESH_TOKEN_REUSE_DETECTED("refresh_token.reuse_detected", Set.of("family_id")),
    /** A login code came back after it was used (RFC 6749, 4.1.2): what it produced is revoked. Always blocked. */
    AUTHORIZATION_CODE_REUSE_DETECTED("authorization_code.reuse_detected", Set.of("family_id")),

    // AI agents and what users allowed them
    AGENT_REGISTERED("agent.registered", Set.of("name", "risky_scopes", "expires_at")),
    AGENT_SUSPENDED("agent.suspended", Set.of("reason")),
    AGENT_ACTIVATED("agent.activated", Set.of()),
    AGENT_SECRET_ROTATED("agent.secret_rotated", Set.of()),
    AGENT_DELETED("agent.deleted", Set.of("name")),
    /** before and after: whether it has a limit, and how many calls a minute. */
    AGENT_LIMIT_CHANGED("agent.limit_changed", Set.of("before", "after")),
    /** The first call over the agent's limit; the others in the same minute are refused without a row. */
    AGENT_LIMIT_REACHED("agent.limit_reached", Set.of("tool", "reported_by", "per_minute")),
    CONSENT_GRANTED("consent.granted", Set.of("duration", "expires_at")),
    CONSENT_DENIED("consent.denied", Set.of()),
    CONSENT_REVOKED("consent.revoked", Set.of("consent_id", "revoked_by", "admin_id")),
    TOKEN_EXCHANGED("token.exchanged", Set.of("consent_id", "resource", "expires_at")),
    /** error: the OAuth error code; reason: a short fixed word saying which rule refused it. */
    TOKEN_EXCHANGE_DENIED("token.exchange_denied", Set.of("error", "reason", "resource")),

    // CIBA: a risky action the user approves on their own device
    CIBA_REQUESTED("ciba.requested", Set.of("request_id", "resource", "binding_message", "expires_at", "order_id")),
    CIBA_REQUEST_DENIED("ciba.request_denied", Set.of("error", "reason", "resource")),
    CIBA_APPROVED("ciba.approved", Set.of("request_id", "binding_message", "method")),
    CIBA_DENIED("ciba.denied", Set.of("request_id", "binding_message")),

    // Apps logging in to the token endpoints: too many wrong client secrets from one address (ip), now blocked.
    CLIENT_AUTH_RATE_LIMITED("client.auth_rate_limited", Set.of("failures")),

    // Apps that registered themselves (POST /register; client_id says which, ip where from)
    CLIENT_REGISTERED("client.registered", Set.of("client_name", "auth_method", "grant_types")),

    // Policies (user_id is the admin). before and after: everything the policy said, so the log still makes sense after
    // later changes.
    POLICY_CREATED("policy.created", Set.of("policy_id", "after")),
    POLICY_CHANGED("policy.changed", Set.of("policy_id", "before", "after")),
    POLICY_RETIRED("policy.retired", Set.of("policy_id", "before")),

    // At a trusted API: decided by AgentPass before the tool acts (POST /internal/api/tool-authorizations), or refused
    // by the API itself and reported (POST /audit/events). user_id and agent_id come from the token the API was shown;
    // reported_by is the API that asked or sent it; the scope the tool needs is in scopes.
    /** tool: the tool it was about to run, after every check passed. */
    MCP_ACCESS_GRANTED("mcp.access_granted", Set.of("tool", "reported_by")),
    /**
     * tool: the tool it refused; reason: a short fixed word such as not_own_record or token_inactive; policy_id: the
     * policy that said no, if one did.
     */
    MCP_ACCESS_DENIED("mcp.access_denied", Set.of("tool", "reason", "reported_by", "policy_id")),
    /** The tool did nothing yet: a person must approve this one action first. reason: which rule asks for it. */
    MCP_APPROVAL_REQUIRED("mcp.approval_required", Set.of("tool", "reason", "reported_by", "policy_id")),

    // Admins (user_id is the account acted on; admin_id says who acted)
    ADMIN_CLIENT_CREATED("admin.client_created", Set.of("admin_id")),
    ADMIN_CLIENT_UPDATED("admin.client_updated", Set.of("admin_id")),
    ADMIN_CLIENT_SECRET_ROTATED("admin.client_secret_rotated", Set.of("admin_id")),
    ADMIN_CLIENT_DELETED("admin.client_deleted", Set.of("admin_id")),
    ADMIN_USER_DISABLED("admin.user_disabled", Set.of("admin_id")),
    ADMIN_USER_ENABLED("admin.user_enabled", Set.of("admin_id")),
    ADMIN_USER_DELETED("admin.user_deleted", Set.of("admin_id")),
    ADMIN_TOTP_RESET("admin.totp_reset", Set.of("admin_id")),
    /** before and after: the role names the account had and has now. */
    ADMIN_ROLES_CHANGED("admin.roles_changed", Set.of("admin_id", "before", "after")),

    // Signing keys (FR-17). by: admin or scheduler; admin_id only when an admin acted. Never any key material.
    KEY_CREATED("key.created", Set.of("kid", "by", "admin_id")),
    /** kid: the key that signs now; retired_kid: the one that signed before; forced: promoted before its time. */
    KEY_PROMOTED("key.promoted", Set.of("kid", "retired_kid", "forced", "by", "admin_id")),
    /** reason: expired (every token it signed has expired) or manual (an admin deleted it, e.g. after a leak). */
    KEY_DELETED("key.deleted", Set.of("kid", "reason", "by", "admin_id"));

    private final String eventType;
    private final Set<String> detailKeys;

    AuditEventType(String eventType, Set<String> detailKeys) {
        this.eventType = eventType;
        this.detailKeys = detailKeys;
    }

    /** The value in {@code audit_events.event_type}. */
    public String eventType() {
        return eventType;
    }

    Set<String> detailKeys() {
        return detailKeys;
    }

    /** Every event name, in this order (for the console's filter). */
    public static List<String> names() {
        return Arrays.stream(values()).map(AuditEventType::eventType).toList();
    }

    public static Optional<AuditEventType> of(String eventType) {
        return Arrays.stream(values()).filter(type -> type.eventType.equals(eventType)).findFirst();
    }
}
