package lk.agentpass.agents;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lk.agentpass.admin.ClientRules;
import lk.agentpass.authn.User;
import lk.agentpass.oauth.ScopeDescriptions;
import lk.agentpass.web.ExactUrls;

/**
 * What an agent registration must look like (FR-10), field by field, before anything is saved. The database
 * checks the most important rule again ({@code risky_scopes <@ allowed_scopes}).
 */
public final class AgentRules {

    static final int MAX_NAME_LENGTH = 100;
    static final int MAX_RESOURCES = 5;
    static final int MAX_REASON_LENGTH = 200;
    /** An agent's permission always ends, and never more than a year ahead: the owner must renew it. */
    static final Duration MAX_LIFETIME = Duration.ofDays(365);
    /**
     * Actions nobody can switch the approval off for, not even an administrator: the person approves every payment.
     * Otherwise whoever registers an agent could let it pay without asking anyone.
     */
    public static final Set<String> ALWAYS_RISKY = Set.of("payments:write");

    private AgentRules() {
    }

    /**
     * A registration as the console sends it; ids and times are text so a bad value becomes a field error.
     *
     * @param ownerUserId      the owner's account id
     * @param expiresAt        ISO-8601 instant, for example {@code 2027-01-31T18:29:59Z}
     * @param allowedResources the APIs it may get delegated tokens for, e.g. {@code https://mcp.medibot.local}
     */
    public record Registration(String name, String ownerUserId, List<String> allowedScopes, List<String> riskyScopes,
            List<String> redirectUris, String expiresAt, List<String> allowedResources) {

        public Registration {
            allowedScopes = allowedScopes == null ? List.of() : List.copyOf(allowedScopes);
            riskyScopes = riskyScopes == null ? List.of() : List.copyOf(riskyScopes);
            redirectUris = redirectUris == null ? List.of() : List.copyOf(redirectUris);
            allowedResources = allowedResources == null ? List.of() : List.copyOf(allowedResources);
        }

        Optional<UUID> owner() {
            try {
                return ownerUserId == null ? Optional.empty() : Optional.of(UUID.fromString(ownerUserId));
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }

        Optional<Instant> expiry() {
            try {
                return expiresAt == null ? Optional.empty() : Optional.of(Instant.parse(expiresAt));
            } catch (DateTimeParseException e) {
                return Optional.empty();
            }
        }
    }

    /**
     * The problems, keyed by field ({@code redirectUris[2]} for one line); empty when the registration is fine.
     *
     * @param owner the account {@code ownerUserId} names, if it exists
     */
    static Map<String, String> check(Registration registration, Optional<User> owner, Instant now) {
        Map<String, String> errors = new LinkedHashMap<>();
        String name = registration.name();
        if (name == null || name.isBlank()) {
            errors.put("name", "A name is required");
        } else if (name.strip().length() > MAX_NAME_LENGTH) {
            errors.put("name", "At most " + MAX_NAME_LENGTH + " characters");
        }

        if (registration.owner().isEmpty()) {
            errors.put("ownerUserId", "Choose the owner's account");
        } else if (owner.isEmpty()) {
            errors.put("ownerUserId", "No such account");
        } else if (owner.get().isDisabled()) {
            errors.put("ownerUserId", "This account is disabled");
        }

        List<String> allowed = registration.allowedScopes();
        if (allowed.isEmpty()) {
            errors.put("allowedScopes", "At least one scope");
        } else if (new HashSet<>(allowed).size() != allowed.size()) {
            errors.put("allowedScopes", "No duplicates");
        } else if (!ScopeDescriptions.supported().containsAll(allowed)) {
            errors.put("allowedScopes", "Allowed: " + String.join(", ", ScopeDescriptions.supported()));
        }

        List<String> risky = registration.riskyScopes();
        if (new HashSet<>(risky).size() != risky.size()) {
            errors.put("riskyScopes", "No duplicates");
        } else if (!allowed.containsAll(risky)) {
            errors.put("riskyScopes", "Risky scopes must be among the allowed scopes");
        } else if (risky.stream().anyMatch(ScopeDescriptions.USER_ONLY::contains)) {
            errors.put("riskyScopes", "openid, profile and email are never risky");
        } else {
            ALWAYS_RISKY.stream().filter(allowed::contains).filter(scope -> !risky.contains(scope)).findFirst()
                    .ifPresent(scope -> errors.put("riskyScopes", scope + " always needs the person's approval"));
        }

        List<String> uris = registration.redirectUris();
        if (uris.isEmpty()) {
            errors.put("redirectUris", "At least one: where users give the agent permission");
        } else if (uris.size() > ClientRules.MAX_REDIRECT_URIS) {
            errors.put("redirectUris", "At most " + ClientRules.MAX_REDIRECT_URIS);
        } else if (new HashSet<>(uris).size() != uris.size()) {
            errors.put("redirectUris", "No duplicates");
        }
        for (int i = 0; i < uris.size(); i++) {
            String problem = ClientRules.redirectUriProblem(uris.get(i));
            if (problem != null) {
                errors.put("redirectUris[" + i + "]", problem);
            }
        }

        List<String> resources = registration.allowedResources();
        if (resources.isEmpty()) {
            errors.put("allowedResources", "At least one: the API the agent calls for users");
        } else if (resources.size() > MAX_RESOURCES) {
            errors.put("allowedResources", "At most " + MAX_RESOURCES);
        } else if (new HashSet<>(resources).size() != resources.size()) {
            errors.put("allowedResources", "No duplicates");
        }
        for (int i = 0; i < resources.size(); i++) {
            String problem = ExactUrls.problem(resources.get(i), "https://mcp.medibot.local");
            if (problem != null) {
                errors.put("allowedResources[" + i + "]", problem);
            }
        }

        Optional<Instant> expiry = registration.expiry();
        if (expiry.isEmpty()) {
            errors.put("expiresAt", "Choose when the agent's permission ends");
        } else if (!expiry.get().isAfter(now)) {
            errors.put("expiresAt", "Must be in the future");
        } else if (expiry.get().isAfter(now.plus(MAX_LIFETIME))) {
            errors.put("expiresAt", "At most one year from now");
        }
        return errors;
    }

    /** What is wrong with the reason for suspending an agent, or empty: 1 to 200 characters of plain text. */
    public static Optional<String> reasonProblem(String reason) {
        if (reason == null || reason.isBlank()) {
            return Optional.of("Say why this agent is suspended");
        }
        if (reason.strip().length() > MAX_REASON_LENGTH) {
            return Optional.of("At most " + MAX_REASON_LENGTH + " characters");
        }
        // Control and invisible direction characters could make the audit log show something else than it holds.
        boolean plain = reason.strip().codePoints().noneMatch(c -> Character.isISOControl(c)
                || Character.getType(c) == Character.FORMAT || Character.getType(c) == Character.SURROGATE);
        return plain ? Optional.empty() : Optional.of("Only plain text on one line");
    }
}
