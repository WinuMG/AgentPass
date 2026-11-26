package lk.agentpass.delegation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The golden rule (FR-12): only what the user, the admin and the request all allow.
 */
class ScopePolicyTest {

    @ParameterizedTest(name = "consent [{0}] ∩ agent [{1}] ∩ asked [{2}] = [{3}]")
    @CsvSource(delimiter = '|', value = {
        // The plan's example
        "book order           | book order pay | book pay        | book",
        "book order           | book order pay | book order      | book order",
        // Order follows the consent, not the request
        "order book           | book order     | book order      | order book",
        // Nothing asked: everything the other two allow
        "book order           | book order pay | ''              | book order",
        // The admin took a scope away after the user allowed it
        "book order           | book           | book order      | book",
        // Asked for something the user never allowed
        "book                 | book order     | order           | ''",
        // Nothing in common at all
        "read                 | book           | book            | ''",
        "''                   | book           | book            | ''"
    })
    void onlyWhatAllThreeAllow(String consent, String agent, String asked, String expected) {
        assertThat(ScopePolicy.intersect(list(consent), list(agent), list(asked))).containsExactlyElementsOf(
                list(expected));
    }

    @Test
    void theFirstRiskyScopeAskedForIsNamed() {
        assertThat(ScopePolicy.riskyAsked(List.of("book", "pay", "order"), Set.of("order", "pay"))).contains("pay");
        assertThat(ScopePolicy.riskyAsked(List.of("book"), Set.of("pay"))).isEmpty();
        assertThat(ScopePolicy.riskyAsked(List.of(), Set.of("pay"))).isEmpty();
    }

    private static List<String> list(String words) {
        return Arrays.stream(words.trim().split("\\s+")).filter(word -> !word.isEmpty()).toList();
    }
}
