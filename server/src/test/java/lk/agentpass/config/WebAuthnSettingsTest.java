package lk.agentpass.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class WebAuthnSettingsTest {

    @ParameterizedTest
    @CsvSource({
        "localhost, http://localhost:8080",
        "localhost, http://localhost:5174",
        "example.com, https://example.com",
        "example.com, https://login.example.com",
        "id.example.com, https://id.example.com:8443"
    })
    void validSettingsPass(String rpId, String origin) {
        assertThatCode(() -> settings(rpId, origin)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @CsvSource({
        "127.0.0.1, http://127.0.0.1:8080",
        "localhost, http://127.0.0.1:8080",
        "example.com, http://example.com",
        "example.com, https://evil.com",
        "example.com, https://notexample.com",
        "login.example.com, https://example.com",
        "localhost, http://localhost:8080/login",
        "localhost:8080, http://localhost:8080",
        "localhost, ftp://localhost"
    })
    void invalidSettingsAreRefused(String rpId, String origin) {
        assertThatThrownBy(() -> settings(rpId, origin))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("agentpass.webauthn");
    }

    private static WebAuthnSettings settings(String rpId, String origin) {
        return new WebAuthnSettings(rpId, "AgentPass", List.of(origin), Duration.ofMinutes(10), 10,
                Duration.ofMinutes(5));
    }
}
