package lk.agentpass.ciba;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What a user may be shown as the thing they approve: plain words only.
 */
class BindingMessagesTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "Pay LKR 2,500 to City Pharmacy",
        "Book Dr. Perera (Asiri) on 12/12 at 10:30 - 50% off!",
        "Order: 2 x Panadol & 1 x Vitamin C #A-17",
        "ඔසුසල ෆාමසියට රු. 2,500 ගෙවන්න",
        "Café crème ? ok",
    })
    void plainMessagesAreKeptAsTheyAre(String message) {
        assertThat(BindingMessages.check(message)).contains(message);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "<b>Pay</b> LKR 2,500",
        "Pay LKR 2,500 \"now\"",
        "Pay `rm`",
        "Pay LKR 2,500\nAlso pay LKR 99,000",
        "Pay LKR 2,500\tto City",
        "Pay LKR ‮005,2",
        "Pay LKR 2,500​ to City",
        "Pay LKR 2,500 to City Pharmacy {x}",
        "Pay =1+1",
    })
    void markupLineBreaksAndInvisibleCharactersAreRefused(String message) {
        assertThat(BindingMessages.check(message)).isEmpty();
    }

    @Test
    void atMostOneHundredCharactersAfterTrimming() {
        String hundred = "a".repeat(100);
        assertThat(BindingMessages.check("  " + hundred + "  ")).contains(hundred);
        assertThat(BindingMessages.check(hundred + "a")).isEmpty();
        assertThat(BindingMessages.check("   ")).isEmpty();
    }
}
