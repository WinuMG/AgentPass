package lk.agentpass.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class IssuerUrlTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "https://id.example.com",
        "https://id.example.com:8443",
        "https://example.com/tenants/a",
        "http://localhost:8080",
        "http://127.0.0.1:8080"
    })
    void validIssuersPass(String issuer) {
        assertThat(IssuerUrl.requireValid(issuer)).isEqualTo(issuer);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
        "   ",
        "id.example.com",
        "/relative",
        "http://id.example.com",
        "ftp://id.example.com",
        "https://id.example.com/",
        "https://id.example.com?x=1",
        "https://id.example.com#frag",
        "https://user:pass@id.example.com",
        "https://id example.com",
        "http://localhost.evil.example"
    })
    void invalidIssuersAreRefused(String issuer) {
        assertThatThrownBy(() -> IssuerUrl.requireValid(issuer))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("agentpass.issuer");
    }
}
