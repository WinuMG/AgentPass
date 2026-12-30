package lk.agentpass.agents;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.agents.AgentRules.Registration;
import lk.agentpass.authn.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * The registration rules for AI agents (FR-10), without a database.
 */
class AgentRulesTest {

    private static final Instant NOW = Instant.parse("2026-11-30T10:00:00Z");
    private static final UUID OWNER = UUID.randomUUID();
    private static final List<String> ALLOWED = List.of("openid", "doctors:read", "payments:write");
    private static final List<String> RESOURCES = List.of("https://mcp.medibot.local");

    @Test
    void aGoodRegistrationHasNoProblems() {
        assertThat(check(registration(), owner(false))).isEmpty();
    }

    @Test
    void riskyScopesMustBeAmongTheAllowedOnes() {
        Registration r = new Registration("MediBot", OWNER.toString(), List.of("doctors:read"),
                List.of("payments:write"), List.of("http://localhost:3000/callback"), in(Duration.ofDays(30)), RESOURCES);

        assertThat(check(r, owner(false))).containsKey("riskyScopes");
    }

    @ParameterizedTest
    @ValueSource(strings = {"openid", "profile", "email"})
    void aScopeThatMeansAPersonIsNeverRisky(String scope) {
        Registration r = new Registration("MediBot", OWNER.toString(), List.of(scope, "doctors:read"),
                List.of(scope), List.of("http://localhost:3000/callback"), in(Duration.ofDays(30)), RESOURCES);

        assertThat(check(r, owner(false))).containsKey("riskyScopes");
    }

    @Test
    void paymentsAlwaysNeedApproval() {
        Registration r = new Registration("MediBot", OWNER.toString(), ALLOWED, List.of("doctors:read"),
                List.of("http://localhost:3000/callback"), in(Duration.ofDays(30)), RESOURCES);

        assertThat(check(r, owner(false)))
                .containsEntry("riskyScopes", "payments:write always needs the person's approval");
    }

    @Test
    void theEndDateMustBeInTheFutureAndAtMostAYearAway() {
        assertThat(check(withExpiry(NOW.toString()), owner(false))).containsEntry("expiresAt", "Must be in the future");
        assertThat(check(withExpiry(in(Duration.ofDays(366))), owner(false)))
                .containsEntry("expiresAt", "At most one year from now");
        assertThat(check(withExpiry(in(Duration.ofDays(365))), owner(false))).isEmpty();
        assertThat(check(withExpiry("next tuesday"), owner(false))).containsKey("expiresAt");
        assertThat(check(withExpiry(null), owner(false))).containsKey("expiresAt");
    }

    @Test
    void theOwnerMustExistAndBeActive() {
        assertThat(check(registration(), Optional.empty())).containsEntry("ownerUserId", "No such account");
        assertThat(check(registration(), owner(true))).containsEntry("ownerUserId", "This account is disabled");
        Registration notAnId = new Registration("MediBot", "kasun@example.com", ALLOWED, List.of(),
                List.of("http://localhost:3000/callback"), in(Duration.ofDays(30)), RESOURCES);
        assertThat(check(notAnId, owner(false))).containsKey("ownerUserId");
    }

    @Test
    void scopesMustBeKnownAndAtLeastOne() {
        assertThat(check(withScopes(List.of()), owner(false))).containsKey("allowedScopes");
        assertThat(check(withScopes(List.of("doctors:read", "launch:rockets")), owner(false)))
                .containsKey("allowedScopes");
        assertThat(check(withScopes(List.of("doctors:read", "doctors:read")), owner(false)))
                .containsEntry("allowedScopes", "No duplicates");
    }

    @Test
    void redirectUrisFollowTheAppRulesLineByLine() {
        Registration none = new Registration("MediBot", OWNER.toString(), ALLOWED, List.of(), List.of(),
                in(Duration.ofDays(30)), RESOURCES);
        Registration bad = new Registration("MediBot", OWNER.toString(), ALLOWED, List.of(),
                List.of("http://localhost:3000/callback", "http://medibot.example.com/cb"), in(Duration.ofDays(30)), RESOURCES);

        assertThat(check(none, owner(false))).containsKey("redirectUris");
        assertThat(check(bad, owner(false))).containsKey("redirectUris[1]").doesNotContainKey("redirectUris[0]");
    }

    @Test
    void apiResourcesAreNeededAndExact() {
        Registration none = withResources(List.of());
        Registration bad = withResources(List.of("https://mcp.medibot.local", "http://api.example.com",
                "https://*.medibot.local", "https://mcp.medibot.local#x", "mcp.medibot.local"));
        Registration local = withResources(List.of("http://localhost:8443/mcp"));

        assertThat(check(none, owner(false))).containsKey("allowedResources");
        assertThat(check(bad, owner(false))).doesNotContainKey("allowedResources[0]")
                .containsKeys("allowedResources[1]", "allowedResources[2]", "allowedResources[3]",
                        "allowedResources[4]");
        assertThat(check(local, owner(false))).isEmpty();
        assertThat(check(withResources(List.of("https://a.example", "https://a.example")), owner(false)))
                .containsEntry("allowedResources", "No duplicates");
    }

    @Test
    void theNameIsNeededAndShort() {
        Registration blank = new Registration("  ", OWNER.toString(), ALLOWED, List.of(),
                List.of("http://localhost:3000/callback"), in(Duration.ofDays(30)), RESOURCES);
        Registration tooLong = new Registration("x".repeat(101), OWNER.toString(), ALLOWED, List.of(),
                List.of("http://localhost:3000/callback"), in(Duration.ofDays(30)), RESOURCES);

        assertThat(check(blank, owner(false))).containsKey("name");
        assertThat(check(tooLong, owner(false))).containsKey("name");
    }

    private static Map<String, String> check(Registration registration, Optional<User> owner) {
        return AgentRules.check(registration, owner, NOW);
    }

    private static Registration registration() {
        return new Registration("MediBot", OWNER.toString(), ALLOWED, List.of("payments:write"),
                List.of("http://localhost:3000/callback"), in(Duration.ofDays(30)), RESOURCES);
    }

    private static Registration withExpiry(String expiresAt) {
        return new Registration("MediBot", OWNER.toString(), ALLOWED, List.of("payments:write"),
                List.of("http://localhost:3000/callback"), expiresAt, RESOURCES);
    }

    private static Registration withScopes(List<String> scopes) {
        return new Registration("MediBot", OWNER.toString(), scopes, List.of(),
                List.of("http://localhost:3000/callback"), in(Duration.ofDays(30)), RESOURCES);
    }

    private static Registration withResources(List<String> resources) {
        return new Registration("MediBot", OWNER.toString(), ALLOWED, List.of("payments:write"),
                List.of("http://localhost:3000/callback"), in(Duration.ofDays(30)), resources);
    }

    private static String in(Duration duration) {
        return NOW.plus(duration).toString();
    }

    private static Optional<User> owner(boolean disabled) {
        User user = User.withPassword("kasun@example.com", "$argon2id$v=19$m=19456,t=2,p=1$c2FsdA$aGFzaA");
        ReflectionTestUtils.setField(user, "id", OWNER);
        ReflectionTestUtils.setField(user, "disabled", disabled);
        return Optional.of(user);
    }
}
