package lk.agentpass.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The one rule for every registered address: apps' and agents' redirect URIs, and the names of APIs. */
class ExactUrlsTest {

    private static final String EXAMPLE = "https://app.example.com/callback";

    @ParameterizedTest
    @ValueSource(strings = {"https://app.example.com/callback", "https://app.example.com:8443/cb?tenant=1",
        "http://localhost:3000/cb", "http://127.0.0.1/cb", "http://[::1]:9000/cb"})
    void oneExactAddressOnHttpsOrOnThisComputerIsFine(String url) {
        assertThat(ExactUrls.problem(url, EXAMPLE)).isNull();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "https://*.example.com/cb          | Must be one exact URL (no wildcards)",
        "https://app example.com/cb        | Not a valid URL",
        "/callback                         | Must be a full URL such as https://app.example.com/callback",
        "javascript:alert(1)               | Must be a full URL such as https://app.example.com/callback",
        "https://app.example.com/cb#here   | Must not contain a #fragment",
        "https://app.example.com@evil.test | Must not contain a user name or password",
        "http://app.example.com/cb         | Must use https (plain http only for localhost)",
        "http://localhost.evil.test/cb     | Must use https (plain http only for localhost)",
        "myapp://callback/x                | Must use https (plain http only for localhost)"})
    void everythingElseIsRefusedWithTheReason(String url, String problem) {
        assertThat(ExactUrls.problem(url, EXAMPLE)).isEqualTo(problem);
    }

    @Test
    void nothingAtAllIsRefusedToo() {
        assertThat(ExactUrls.problem(null, EXAMPLE)).isNotNull();
        assertThat(ExactUrls.problem(" ", EXAMPLE)).isNotNull();
        assertThat(ExactUrls.isLoopback(null)).isFalse();
    }
}
