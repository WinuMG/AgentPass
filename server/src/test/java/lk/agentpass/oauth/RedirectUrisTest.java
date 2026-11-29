package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Redirect URIs match letter by letter; only a loopback IP's port may differ (OAuth 2.1, Section 8.4.2).
 */
class RedirectUrisTest {

    @ParameterizedTest(name = "{0} registered, {1} asked: {2}")
    @CsvSource({
        // exact matches always work
        "https://app.example.com/cb,         https://app.example.com/cb,          true",
        "http://localhost:3000/callback,     http://localhost:3000/callback,      true",
        // a loopback IP: any port, everything else exact
        "http://127.0.0.1:3000/callback,     http://127.0.0.1:51234/callback,     true",
        "http://127.0.0.1/callback,          http://127.0.0.1:8765/callback,      true",
        "http://[::1]:3000/callback,         http://[::1]:49152/callback,         true",
        "http://127.0.0.1:3000/callback?x=1, http://127.0.0.1:4000/callback?x=1,  true",
        "http://127.0.0.1:3000/callback,     http://127.0.0.1:4000/callback/,     false",
        "http://127.0.0.1:3000/callback,     http://127.0.0.1:4000/other,         false",
        "http://127.0.0.1:3000/callback,     http://127.0.0.1:4000/callback?x=1,  false",
        "http://127.0.0.1:3000/callback,     http://127.0.0.2:3000/callback,      false",
        "http://127.0.0.1:3000/callback,     http://[::1]:3000/callback,          false",
        "http://127.0.0.1:3000/callback,     https://127.0.0.1:3000/callback,     false",
        "http://127.0.0.1:3000/callback,     http://evil@127.0.0.1:3000/callback, false",
        "http://127.0.0.1:3000/callback,     http://127.0.0.1:4000/callback#x,    false",
        // localhost and https stay exact
        "http://localhost:3000/callback,     http://localhost:4000/callback,      false",
        "https://app.example.com/cb,         https://app.example.com:8443/cb,     false",
        "https://app.example.com/cb,         https://app.example.com/CB,          false",
    })
    void matches(String registered, String requested, boolean expected) {
        assertThat(RedirectUris.matches(List.of(registered), requested)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({"not a uri", "''", "http://127.0.0.1:99999999999/x"})
    void garbageNeverMatches(String requested) {
        assertThat(RedirectUris.matches(List.of("http://127.0.0.1:3000/callback"), requested)).isFalse();
    }
}
