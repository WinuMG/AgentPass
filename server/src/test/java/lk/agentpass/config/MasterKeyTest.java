package lk.agentpass.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MasterKeyTest {

    @Test
    void base64Of32BytesIsAccepted() {
        String value = Base64.getEncoder().encodeToString(new byte[32]);

        assertThat(new MasterKey(value).bytes()).hasSize(32);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 16, 31, 33, 64})
    void otherLengthsAreRefusedWithoutShowingTheValue(int length) {
        byte[] raw = new byte[length];
        Arrays.fill(raw, (byte) 'S');
        String value = Base64.getEncoder().encodeToString(raw);

        assertThatThrownBy(() -> new MasterKey(value).bytes())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("exactly 32 bytes")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(value));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "${AGENTPASS_MASTER_KEY}"})
    void unsetValueSaysSo(String value) {
        assertThatThrownBy(() -> new MasterKey(value).bytes())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("is not set");
    }

    @Test
    void textThatIsNotBase64IsRefusedWithoutShowingIt() {
        assertThatThrownBy(() -> new MasterKey("not base64 !!! secret-ish").bytes())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not valid Base64")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("secret-ish"));
    }

    @Test
    void missingValueIsRefused() {
        assertThatThrownBy(() -> new MasterKey(null).bytes()).hasMessageContaining("is not set");
    }

    @Test
    void toStringNeverShowsTheKey() {
        String value = Base64.getEncoder().encodeToString(new byte[32]);

        assertThat(new MasterKey(value).toString()).doesNotContain(value).isEqualTo("MasterKey[******]");
    }
}
