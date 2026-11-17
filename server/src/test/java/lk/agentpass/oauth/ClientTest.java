package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link Client}: the dev-data update logic and the guarantees its getters give callers.
 */
class ClientTest {

    private static final List<String> REDIRECTS = List.of("http://localhost:3000/callback");

    @Test
    void confidentialAndPublicClientsAreTold() {
        Client confidential = Client.confidential("a", "A", ClientSecrets.hash("s"), REDIRECTS, List.of(), List.of());
        Client publicClient = Client.publicClient("b", "B", REDIRECTS, List.of(), List.of());

        assertThat(confidential.isConfidential()).isTrue();
        assertThat(confidential.getSecretHash()).isEqualTo(ClientSecrets.hash("s"));
        assertThat(publicClient.isConfidential()).isFalse();
        assertThat(publicClient.getSecretHash()).isNull();
    }

    @Test
    void updateFromChangesNothingWhenEverythingIsTheSame() {
        Client existing = testApp(List.of(GrantTypes.AUTHORIZATION_CODE));

        assertThat(existing.updateFrom(testApp(List.of(GrantTypes.AUTHORIZATION_CODE)))).isFalse();
    }

    @Test
    void updateFromCopiesNewGrantTypesScopesAndRedirects() {
        Client existing = testApp(List.of(GrantTypes.AUTHORIZATION_CODE));
        Client wanted = Client.confidential("test-app", "Test App v2", ClientSecrets.hash("new-secret"),
                List.of("http://localhost:3000/callback", "http://localhost:3001/callback"),
                List.of("openid", "doctors:read"),
                List.of(GrantTypes.AUTHORIZATION_CODE, GrantTypes.REFRESH_TOKEN, GrantTypes.CLIENT_CREDENTIALS));

        assertThat(existing.updateFrom(wanted)).isTrue();

        assertThat(existing.getId()).isEqualTo("test-app");
        assertThat(existing.getName()).isEqualTo("Test App v2");
        assertThat(existing.getSecretHash()).isEqualTo(ClientSecrets.hash("new-secret"));
        assertThat(existing.getRedirectUris()).hasSize(2);
        assertThat(existing.getAllowedScopes()).containsExactly("openid", "doctors:read");
        assertThat(existing.getGrantTypes()).containsExactly(GrantTypes.AUTHORIZATION_CODE,
                GrantTypes.REFRESH_TOKEN, GrantTypes.CLIENT_CREDENTIALS);
        assertThat(existing.updateFrom(wanted)).as("idempotent").isFalse();
    }

    @Test
    void aChangedOrderOfGrantTypesCountsAsAChange() {
        Client existing = testApp(List.of(GrantTypes.AUTHORIZATION_CODE, GrantTypes.REFRESH_TOKEN));

        assertThat(existing.updateFrom(testApp(List.of(GrantTypes.REFRESH_TOKEN, GrantTypes.AUTHORIZATION_CODE))))
                .isTrue();
    }

    @Test
    void updateFromCopiesTheArraysSoTheSourceCannotChangeTheClientLater() {
        List<String> scopes = new ArrayList<>(List.of("openid"));
        Client wanted = Client.confidential("test-app", "Test App", null, REDIRECTS, scopes, List.of());
        scopes.add("payments:write");
        Client existing = testApp(List.of());

        existing.updateFrom(wanted);

        assertThat(existing.getAllowedScopes()).containsExactly("openid");
    }

    @Test
    void gettersCannotBeUsedToChangeTheClient() {
        Client client = testApp(List.of(GrantTypes.AUTHORIZATION_CODE));

        assertThatThrownBy(() -> client.getAllowedScopes().add("payments:write"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> client.getGrantTypes().add(GrantTypes.CLIENT_CREDENTIALS))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> client.getRedirectUris().add("https://evil.example"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void toStringShowsTheIdButNeverTheSecretHash() {
        Client client = testApp(List.of());

        assertThat(client.toString()).isEqualTo("Client[id=test-app]").doesNotContain(client.getSecretHash());
    }

    @Test
    void pkceIsRequiredUnlessAConfidentialAppTurnsItOff() {
        Client confidential = testApp(List.of(GrantTypes.AUTHORIZATION_CODE));
        Client publicClient = Client.publicClient("spa", "SPA", REDIRECTS, List.of("openid"),
                List.of(GrantTypes.AUTHORIZATION_CODE));

        assertThat(confidential.requiresPkce()).isTrue();
        assertThat(publicClient.requiresPkce()).isTrue();
        confidential.changeRequirePkce(false);
        assertThat(confidential.requiresPkce()).isFalse();
        assertThatThrownBy(() -> publicClient.changeRequirePkce(false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> publicClient.update("SPA", REDIRECTS, List.of("openid"),
                List.of(GrantTypes.AUTHORIZATION_CODE), false)).isInstanceOf(IllegalArgumentException.class);
        assertThat(publicClient.requiresPkce()).isTrue();
    }

    @Test
    void updateFromPutsRequirePkceBack() {
        Client existing = testApp(List.of(GrantTypes.AUTHORIZATION_CODE));
        existing.changeRequirePkce(false);

        assertThat(existing.updateFrom(testApp(List.of(GrantTypes.AUTHORIZATION_CODE)))).isTrue();
        assertThat(existing.requiresPkce()).isTrue();
    }

    private static Client testApp(List<String> grantTypes) {
        return Client.confidential("test-app", "Test App", ClientSecrets.hash("test-secret"), REDIRECTS,
                List.of("openid", "email"), grantTypes);
    }
}
