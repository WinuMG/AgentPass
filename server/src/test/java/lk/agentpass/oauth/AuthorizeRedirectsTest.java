package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.util.UriComponentsBuilder;

class AuthorizeRedirectsTest {

    @Test
    void codeAndStateAreAdded() {
        String url = AuthorizeRedirects.code(request("http://localhost:3000/callback", "xyz"), "abc_-123");

        assertThat(url).isEqualTo("http://localhost:3000/callback?code=abc_-123&state=xyz");
    }

    @Test
    void stateWithSpecialCharactersComesBackExactly() {
        String state = "a b&c={x}%20ü#frag";

        String url = AuthorizeRedirects.code(request("http://localhost:3000/callback", state), "abc");

        String encoded = UriComponentsBuilder.fromUriString(url).build().getQueryParams().getFirst("state");
        assertThat(URLDecoder.decode(encoded, StandardCharsets.UTF_8)).isEqualTo(state);
        assertThat(url).doesNotContain("#").doesNotContain("{");
    }

    @Test
    void queryOfTheRegisteredUriIsKept() {
        String url = AuthorizeRedirects.code(request("https://app.example/cb?tenant=7", "s"), "abc");

        assertThat(url).isEqualTo("https://app.example/cb?tenant=7&code=abc&state=s");
    }

    @Test
    void missingStateIsLeftOut() {
        String url = AuthorizeRedirects.error("http://localhost:3000/callback", "access_denied", "Denied", null);

        assertThat(url).isEqualTo("http://localhost:3000/callback?error=access_denied&error_description=Denied");
    }

    private static AuthorizationRequest request(String redirectUri, String state) {
        return new AuthorizationRequest("test-app", redirectUri, List.of("openid"), state,
                AuthorizeRequestValidatorTest.CHALLENGE, null);
    }
}
