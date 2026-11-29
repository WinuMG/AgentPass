package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.util.UriComponentsBuilder;

class AuthorizeRedirectsTest {

    private static final String ISSUER = "http://localhost:8080";
    private static final String ISS = "&iss=http%3A%2F%2Flocalhost%3A8080";

    private final AuthorizeRedirects redirects = new AuthorizeRedirects(ISSUER);

    @Test
    void codeStateAndIssuerAreAdded() {
        String url = redirects.code(request("http://localhost:3000/callback", "xyz"), "abc_-123");

        assertThat(url).isEqualTo("http://localhost:3000/callback?code=abc_-123&state=xyz" + ISS);
    }

    @Test
    void stateWithSpecialCharactersComesBackExactly() {
        String state = "a b&c={x}%20ü#frag";

        String url = redirects.code(request("http://localhost:3000/callback", state), "abc");

        String encoded = UriComponentsBuilder.fromUriString(url).build().getQueryParams().getFirst("state");
        assertThat(URLDecoder.decode(encoded, StandardCharsets.UTF_8)).isEqualTo(state);
        assertThat(url).doesNotContain("#").doesNotContain("{");
    }

    @Test
    void queryOfTheRegisteredUriIsKept() {
        String url = redirects.code(request("https://app.example/cb?tenant=7", "s"), "abc");

        assertThat(url).isEqualTo("https://app.example/cb?tenant=7&code=abc&state=s" + ISS);
    }

    @Test
    void missingStateIsLeftOutAndTheIssuerStays() {
        String url = redirects.error("http://localhost:3000/callback", "access_denied", "Denied", null);

        assertThat(url).isEqualTo("http://localhost:3000/callback?error=access_denied&error_description=Denied" + ISS);
    }

    private static AuthorizationRequest request(String redirectUri, String state) {
        return new AuthorizationRequest("test-app", redirectUri, List.of("openid"), state,
                AuthorizeRequestValidatorTest.CHALLENGE, null, null);
    }
}
