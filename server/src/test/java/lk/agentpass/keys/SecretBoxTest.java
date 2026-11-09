package lk.agentpass.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class SecretBoxTest {

    private static final byte[] PLAIN = "{\"d\":\"private part\"}".getBytes(StandardCharsets.UTF_8);
    private static final byte[] CONTEXT = "signing_key:kid-1".getBytes(StandardCharsets.UTF_8);

    private final SecretBox box = new SecretBox(key((byte) 1));

    @Test
    void decryptGivesBackWhatWasEncrypted() {
        assertThat(box.decrypt(box.encrypt(PLAIN, CONTEXT), CONTEXT)).isEqualTo(PLAIN);
    }

    @Test
    void outputIsIvThenCiphertextThenTag() {
        byte[] sealed = box.encrypt(PLAIN, CONTEXT);

        assertThat(sealed).hasSize(SecretBox.IV_BYTES + PLAIN.length + SecretBox.TAG_BITS / 8);
        assertThat(new String(sealed, StandardCharsets.ISO_8859_1)).doesNotContain("private part");
    }

    @Test
    void sameInputGivesDifferentOutputEachTime() {
        byte[] first = box.encrypt(PLAIN, CONTEXT);
        byte[] second = box.encrypt(PLAIN, CONTEXT);

        assertThat(first).isNotEqualTo(second);
        assertThat(Arrays.copyOf(first, SecretBox.IV_BYTES)).isNotEqualTo(Arrays.copyOf(second, SecretBox.IV_BYTES));
    }

    @Test
    void changingAnyOneByteIsDetected() {
        byte[] sealed = box.encrypt(PLAIN, CONTEXT);
        // first IV byte, a ciphertext byte, the last tag byte, and every other position
        for (int i = 0; i < sealed.length; i++) {
            byte[] changed = sealed.clone();
            changed[i] ^= 0x01;
            int position = i;
            assertThatThrownBy(() -> box.decrypt(changed, CONTEXT))
                    .as("byte %d", position)
                    .isInstanceOf(SecretBoxException.class);
        }
    }

    @Test
    void wrongContextIsRefused() {
        byte[] sealed = box.encrypt(PLAIN, CONTEXT);

        assertThatThrownBy(() -> box.decrypt(sealed, "signing_key:kid-2".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(SecretBoxException.class);
    }

    @Test
    void wrongMasterKeyIsRefused() {
        byte[] sealed = box.encrypt(PLAIN, CONTEXT);

        assertThatThrownBy(() -> new SecretBox(key((byte) 2)).decrypt(sealed, CONTEXT))
                .isInstanceOf(SecretBoxException.class);
    }

    @Test
    void tooShortInputIsRefused() {
        assertThatThrownBy(() -> box.decrypt(new byte[SecretBox.IV_BYTES + 15], CONTEXT))
                .isInstanceOf(SecretBoxException.class);
        assertThatThrownBy(() -> box.decrypt(null, CONTEXT)).isInstanceOf(SecretBoxException.class);
    }

    @Test
    void theGivenKeyArrayIsWiped() {
        byte[] keyBytes = key((byte) 9);

        new SecretBox(keyBytes);

        assertThat(keyBytes).containsOnly(0);
    }

    private static byte[] key(byte fill) {
        byte[] key = new byte[32];
        Arrays.fill(key, fill);
        return key;
    }
}
