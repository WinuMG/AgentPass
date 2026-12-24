package lk.agentpass.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import lk.agentpass.config.ResourceServers.Api;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The list of APIs: a bad entry stops the server instead of issuing strange tokens.
 */
class ResourceServersTest {

    private static final List<String> SCOPES = List.of("doctors:read");

    @Test
    void anApiIsFoundByItsExactNameOneTrailingSlashAside() {
        ResourceServers apis = new ResourceServers(List.of(api("https://mcp.medibot.local", "MediBot", SCOPES)));

        assertThat(apis.find("https://mcp.medibot.local")).isPresent();
        assertThat(apis.find("https://mcp.medibot.local/")).isPresent();
        assertThat(apis.find("https://MCP.medibot.local")).isEmpty();
        assertThat(apis.find("https://mcp.medibot.local/x")).isEmpty();
        assertThat(apis.find(null)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"mcp.medibot.local", "http://mcp.medibot.local", "https://mcp.medibot.local#x",
        "https://mcp.medibot.local?x=1", "https://user@mcp.medibot.local", ""})
    void aBadNameStopsTheStart(String uri) {
        assertThatThrownBy(() -> api(uri, "API", SCOPES)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void plainHttpIsOnlyForThisComputer() {
        assertThat(api("http://localhost:8000", "Local", SCOPES).uri()).isEqualTo("http://localhost:8000");
    }

    @Test
    void scopesMustBeKnownAndNeverTheLoginOnes() {
        assertThatThrownBy(() -> api("https://a.example", "A", List.of("openid")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> api("https://a.example", "A", List.of("rockets:launch")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> api("https://a.example", "A", List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> api("https://a.example", " ", SCOPES))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anApiListedTwiceStopsTheStart() {
        assertThatThrownBy(() -> new ResourceServers(List.of(api("https://a.example", "A", SCOPES),
                api("https://a.example/", "A again", SCOPES)))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void onlyTheOwnerMayUseUpATokenAndWithoutAnOwnerAnyApiMay() {
        ResourceServers apis = new ResourceServers(List.of(
                new Api("https://pay.example", "Pay", SCOPES, "pay-api"),
                new Api("https://open.example", "Open", SCOPES, " ")));

        assertThat(apis.mayUseUp("pay-api", List.of("https://pay.example"))).isTrue();
        assertThat(apis.mayUseUp("other-api", List.of("https://pay.example"))).isFalse();
        assertThat(apis.mayUseUp("other-api", List.of("https://open.example"))).isTrue();
        assertThat(apis.mayUseUp("other-api", List.of("https://open.example", "https://pay.example"))).isFalse();
    }

    private static Api api(String uri, String name, List<String> scopes) {
        return new Api(uri, name, scopes, null);
    }
}
