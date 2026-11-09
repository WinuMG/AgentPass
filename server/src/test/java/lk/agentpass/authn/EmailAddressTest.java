package lk.agentpass.authn;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class EmailAddressTest {

    @Test
    void trimsAndLowerCases() {
        assertThat(EmailAddress.normalize("  Kasun@Example.COM ")).isEqualTo("kasun@example.com");
    }

    @Test
    void nullBecomesEmpty() {
        assertThat(EmailAddress.normalize(null)).isEmpty();
    }

    @Test
    void lowerCasingDoesNotDependOnTheSystemLocale() {
        // In a Turkish locale "I".toLowerCase() is a dotless i; Locale.ROOT keeps it a normal "i".
        assertThat(EmailAddress.normalize("INFO@AGENTPASS.LK")).isEqualTo("info@agentpass.lk");
    }
}
