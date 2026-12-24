package lk.agentpass.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class SecretsTest {

    @Test
    void aRandomValueHas256BitsInUrlSafeCharactersAndNeverRepeats() {
        // 32 bytes are 43 Base64-URL characters without padding.
        assertThat(Secrets.random()).matches("[A-Za-z0-9_-]{43}");
        assertThat(Stream.generate(Secrets::random).limit(1000).collect(Collectors.toSet())).hasSize(1000);
    }

    @Test
    void aShorterNameHasTheAskedSize() {
        assertThat(Secrets.random(16)).matches("[A-Za-z0-9_-]{22}");
    }

    @Test
    void theHashIsPlainSha256() {
        // The example of FIPS 180-2, B.1.
        assertThat(Secrets.sha256Hex("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }
}
