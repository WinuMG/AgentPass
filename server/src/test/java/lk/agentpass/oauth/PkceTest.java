package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PkceTest {

    // Test vector from RFC 7636, Appendix B
    private static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
    private static final String CHALLENGE = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";

    @Test
    void acceptsMatchingVerifier() {
        assertThat(Pkce.verify(VERIFIER, CHALLENGE)).isTrue();
    }

    @ParameterizedTest
    @CsvSource({
        "wrong-verifier-wrong-verifier-wrong-verifier-123, E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
        "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk, E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cX",
        "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk, dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
    })
    void rejectsMismatch(String verifier, String challenge) {
        assertThat(Pkce.verify(verifier, challenge)).isFalse();
    }

    @Test
    void rejectsMissingValues() {
        assertThat(Pkce.verify(null, CHALLENGE)).isFalse();
        assertThat(Pkce.verify(VERIFIER, null)).isFalse();
    }
}
