package lk.agentpass.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The text rule for names and messages chosen outside AgentPass.
 */
class PlainTextTest {

    @ParameterizedTest
    @ValueSource(strings = {"MediBot Desktop", "Claude (MCP) client - v2.1", "ඔසුසල", "Dr. Perera's app #3"})
    void plainNamesAreKept(String name) {
        assertThat(PlainText.check(name, 100)).contains(name);
    }

    @ParameterizedTest
    @ValueSource(strings = {"<b>Google</b>", "App\nwith a second line", "Goo​gle", "‮elgoog", "a\"b"})
    void markupAndInvisibleCharactersAreRefused(String name) {
        assertThat(PlainText.check(name, 100)).isEmpty();
    }

    @Test
    void theLimitCountsCharactersNotBytes() {
        assertThat(PlainText.check("ඔ".repeat(10), 10)).isPresent();
        assertThat(PlainText.check("ඔ".repeat(11), 10)).isEmpty();
        assertThat(PlainText.check("  trimmed  ", 7)).contains("trimmed");
    }
}
