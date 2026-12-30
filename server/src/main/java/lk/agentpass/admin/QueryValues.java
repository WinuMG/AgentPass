package lk.agentpass.admin;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Reads the filters of a search from the address. An empty one is {@code null}; one that does not parse is a problem
 * with its field, never silently ignored.
 */
final class QueryValues {

    private final Map<String, String> problems = new LinkedHashMap<>();

    /** The problems so far, by field; more can be added. */
    Map<String, String> problems() {
        return problems;
    }

    UUID uuid(String value, String field) {
        if (value.isEmpty()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            problems.put(field, "Not a valid id");
            return null;
        }
    }

    Instant instant(String value, String field) {
        if (value.isEmpty()) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException e) {
            problems.put(field, "Use an ISO-8601 time such as 2026-12-07T10:00:00Z");
            return null;
        }
    }
}
