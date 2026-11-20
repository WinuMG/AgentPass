package lk.agentpass.consents;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * How long a user lets an agent act for them. A fixed list: the page sends one of these words, never a number of
 * seconds, so nobody can ask for "forever".
 */
public enum ConsentDuration {

    ONE_HOUR("1h", Duration.ofHours(1)),
    ONE_DAY("1d", Duration.ofDays(1)),
    SEVEN_DAYS("7d", Duration.ofDays(7));

    private final String value;
    private final Duration length;

    ConsentDuration(String value, Duration length) {
        this.value = value;
        this.length = length;
    }

    public String value() {
        return value;
    }

    public Duration length() {
        return length;
    }

    /** The words the consent page offers, shortest first. */
    public static List<String> choices() {
        return Arrays.stream(values()).map(ConsentDuration::value).toList();
    }

    public static Optional<ConsentDuration> of(String value) {
        return Arrays.stream(values()).filter(duration -> duration.value.equals(value)).findFirst();
    }
}
