package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.oauth.ClientAuthentication.Authenticated;
import lk.agentpass.oauth.ClientAuthentication.Failed;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

class ClientAuthenticatorTest {

    private static final String SECRET = "test-secret";

    private final ClientRepository clients = mock(ClientRepository.class);
    private final ClientAuthLimiter limiter = mock(ClientAuthLimiter.class);
    private final AgentAccess agentAccess = mock(AgentAccess.class);
    private final ClientAuthenticator authenticator = new ClientAuthenticator(new ClientCache(clients),
            agentAccess, limiter);

    @BeforeEach
    void registerClients() {
        when(clients.findById(anyString())).thenReturn(Optional.empty());
        when(clients.findById("test-app")).thenReturn(Optional.of(confidential("test-app", SECRET)));
        when(clients.findById("odd-app")).thenReturn(Optional.of(confidential("odd-app", "p@ss:w rd+/ü")));
        when(clients.findById("spa")).thenReturn(Optional.of(Client.publicClient(
                "spa", "SPA", List.of("http://localhost:3000/callback"), List.of("openid"),
                List.of("authorization_code"))));
    }

    @Test
    void basicWithTheRightSecretPasses() {
        assertAuthenticated(authenticator.authenticate(basic("test-app", SECRET), form()), "test-app");
    }

    @Test
    void basicSchemeNameIgnoresCase() {
        String header = "basic " + basic("test-app", SECRET).substring("Basic ".length());

        assertAuthenticated(authenticator.authenticate(header, form()), "test-app");
    }

    @Test
    void formSecretPasses() {
        assertAuthenticated(authenticator.authenticate(null, form("client_id", "test-app", "client_secret", SECRET)),
                "test-app");
    }

    @Test
    void basicCredentialsAreUrlDecoded() {
        String encoded = "odd-app:" + "p%40ss%3Aw+rd%2B%2F%C3%BC";
        String header = "Basic " + Base64.getEncoder().encodeToString(encoded.getBytes(StandardCharsets.UTF_8));

        assertAuthenticated(authenticator.authenticate(header, form()), "odd-app");
    }

    // Failed logins are counted per address (ClientAuthLimiter)

    @Test
    void wrongAndUnknownCredentialsAreCounted() {
        authenticator.authenticate(basic("test-app", "wrong"), form());
        authenticator.authenticate(basic("no-such-app", SECRET), form());

        verify(limiter, times(2)).recordFailure(any());
    }

    @Test
    void aRightSecretIsNotCounted() {
        authenticator.authenticate(basic("test-app", SECRET), form());

        verify(limiter, never()).recordFailure(any());
    }

    @Test
    void aBlockedAgentWithItsRightSecretIsRefusedButNotCounted() {
        // Otherwise a suspended agent that keeps retrying would block its whole address (and the APIs next to it).
        when(agentAccess.isBlocked("test-app")).thenReturn(true);

        assertInvalidClient(authenticator.authenticate(basic("test-app", SECRET), form()));
        verify(limiter, never()).recordFailure(any());
    }

    @Test
    void pastTheLimitWrongSecretsGetTooManyAndAreNoLongerCounted() {
        when(limiter.isBlocked(any())).thenReturn(true);

        assertThat(authenticator.authenticate(basic("test-app", "wrong"), form()))
                .isEqualTo(new Failed("invalid_client", ClientAuthenticator.TOO_MANY, true, true));
        verify(limiter, never()).recordFailure(any());
    }

    @Test
    void pastTheLimitTheRightSecretStillWorks() {
        // Otherwise one bad caller could lock out every app behind the same address.
        when(limiter.isBlocked(any())).thenReturn(true);

        assertAuthenticated(authenticator.authenticate(basic("test-app", SECRET), form()), "test-app");
    }

    @Test
    void pastTheLimitASuspendedAgentStillGetsTheSameAnswerAsAWrongSecret() {
        when(limiter.isBlocked(any())).thenReturn(true);
        when(agentAccess.isBlocked("test-app")).thenReturn(true);

        assertThat(authenticator.authenticate(basic("test-app", SECRET), form()))
                .isEqualTo(authenticator.authenticate(basic("test-app", "wrong"), form()));
    }

    @Test
    void wrongSecretAndUnknownClientGetTheSameAnswer() {
        ClientAuthentication wrongSecret = authenticator.authenticate(basic("test-app", "wrong"), form());
        ClientAuthentication unknownClient = authenticator.authenticate(basic("no-such-app", SECRET), form());

        assertThat(wrongSecret).isEqualTo(new Failed("invalid_client", ClientAuthenticator.BAD_CLIENT, true));
        assertThat(unknownClient).isEqualTo(wrongSecret);
    }

    @Test
    void formFailureIsNotMarkedAsBasic() {
        ClientAuthentication result =
                authenticator.authenticate(null, form("client_id", "test-app", "client_secret", "wrong"));

        assertThat(result).isEqualTo(new Failed("invalid_client", ClientAuthenticator.BAD_CLIENT, false));
    }

    @Test
    void confidentialClientWithoutASecretIsRefused() {
        assertInvalidClient(authenticator.authenticate(null, form("client_id", "test-app")));
    }

    @Test
    void noCredentialsAtAllIsRefused() {
        assertInvalidClient(authenticator.authenticate(null, form()));
    }

    @Test
    void headerAndFormSecretTogetherIsInvalidRequest() {
        ClientAuthentication result = authenticator.authenticate(basic("test-app", SECRET),
                form("client_secret", SECRET));

        assertThat(result).isInstanceOfSatisfying(Failed.class,
                failed -> assertThat(failed.error()).isEqualTo("invalid_request"));
    }

    @Test
    void formClientIdMustMatchTheBasicOne() {
        assertAuthenticated(authenticator.authenticate(basic("test-app", SECRET), form("client_id", "test-app")),
                "test-app");
        assertThat(authenticator.authenticate(basic("test-app", SECRET), form("client_id", "odd-app")))
                .isInstanceOfSatisfying(Failed.class,
                        failed -> assertThat(failed.error()).isEqualTo("invalid_request"));
    }

    @Test
    void otherAuthorizationSchemesAreRefused() {
        assertInvalidClient(authenticator.authenticate("Bearer abc", form()));
    }

    @Test
    void publicClientNamesItself() {
        assertAuthenticated(authenticator.authenticate(null, form("client_id", "spa")), "spa");
    }

    @Test
    void publicClientSendingASecretIsRefused() {
        assertInvalidClient(authenticator.authenticate(null, form("client_id", "spa", "client_secret", "x")));
    }

    @Test
    void basicHeaderWithoutAColonIsRefused() {
        assertThat(ClientAuthenticator.parseBasic(base64("test-app"))).isEmpty();
        assertInvalidClient(authenticator.authenticate("Basic " + base64("test-app"), form()));
    }

    @Test
    void basicHeaderThatIsNotBase64IsRefused() {
        assertThat(ClientAuthenticator.parseBasic("%%%not-base64")).isEmpty();
        assertInvalidClient(authenticator.authenticate("Basic %%%not-base64", form()));
    }

    @Test
    void basicHeaderWithBrokenPercentEncodingIsRefused() {
        assertThat(ClientAuthenticator.parseBasic(base64("test-app:%zz"))).isEmpty();
    }

    @Test
    void colonInTheSecretIsKept() {
        assertThat(ClientAuthenticator.parseBasic(base64("id:a:b:c")))
                .hasValueSatisfying(parts -> assertThat(parts).containsExactly("id", "a:b:c"));
    }

    private static void assertAuthenticated(ClientAuthentication result, String clientId) {
        assertThat(result).isInstanceOfSatisfying(Authenticated.class,
                ok -> assertThat(ok.client().getId()).isEqualTo(clientId));
    }

    private static void assertInvalidClient(ClientAuthentication result) {
        assertThat(result).isInstanceOfSatisfying(Failed.class,
                failed -> assertThat(failed.error()).isEqualTo("invalid_client"));
    }

    private static Client confidential(String id, String secret) {
        return Client.confidential(id, id, ClientSecrets.hash(secret), List.of("http://localhost:3000/callback"),
                List.of("openid"), List.of("authorization_code"));
    }

    private static String basic(String id, String secret) {
        return "Basic " + base64(id + ":" + secret);
    }

    private static String base64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static MultiValueMap<String, String> form(String... pairs) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            form.add(pairs[i], pairs[i + 1]);
        }
        return form;
    }
}
