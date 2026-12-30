package lk.agentpass.policy;

import java.time.LocalTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * Reads the settings of a policy ({@code policies.config}) into its {@link PolicyRule}, strictly: a missing, unknown or
 * strange field is an error, never a guess.
 *
 * <pre>
 * SCOPE_RESTRICTION  {"scopes": ["medicine:order"]}
 * TIME_WINDOW        {"actions": ["book_appointment"], "start": "08:00", "end": "18:00", "timeZone": "Asia/Colombo"}
 * ACTION_APPROVAL    {"actions": ["book_appointment"]}
 * </pre>
 */
final class PolicyConfig {

    private static final int MAX_NAMES = 50;
    private static final Pattern TIME = Pattern.compile("([01][0-9]|2[0-3]):[0-5][0-9]");

    /** The outcome of {@link #read}. */
    sealed interface Read {

        record Valid(PolicyRule rule) implements Read {
        }

        /** @param problems by field, for the form */
        record Invalid(Map<String, String> problems) implements Read {
        }
    }

    private final JsonNode config;
    private final Map<String, String> problems = new LinkedHashMap<>();

    private PolicyConfig(JsonNode config) {
        this.config = config;
    }

    static Read read(PolicyType type, JsonNode config) {
        if (config == null || !config.isObject()) {
            return new Read.Invalid(Map.of("config", "The settings are missing"));
        }
        PolicyConfig reader = new PolicyConfig(config);
        PolicyRule rule = switch (type) {
            case SCOPE_RESTRICTION -> reader.scopeRestriction();
            case TIME_WINDOW -> reader.timeWindow();
            case ACTION_APPROVAL -> reader.actionApproval();
        };
        return rule == null || !reader.problems.isEmpty() ? new Read.Invalid(reader.problems) : new Read.Valid(rule);
    }

    private PolicyRule scopeRestriction() {
        only(Set.of("scopes"));
        return new ScopeRestriction(names("scopes", "Choose at least one permission"));
    }

    private PolicyRule actionApproval() {
        only(Set.of("actions"));
        Set<String> actions = names("actions", "Choose at least one action");
        if (!ActionApproval.SUPPORTED.containsAll(actions)) {
            problems.put("actions", "Only these can ask for an approval: "
                    + String.join(", ", ActionApproval.SUPPORTED));
        }
        return new ActionApproval(actions);
    }

    private PolicyRule timeWindow() {
        only(Set.of("actions", "start", "end", "timeZone"));
        Set<String> actions = names("actions", "Choose at least one action");
        LocalTime start = time("start");
        LocalTime end = time("end");
        if (start != null && start.equals(end)) {
            problems.put("end", "The end must be another time than the start");
        }
        String zone = text("timeZone");
        if (zone == null || !ZoneId.getAvailableZoneIds().contains(zone)) {
            problems.put("timeZone", "Use a time zone like Asia/Colombo");
        }
        return problems.isEmpty() ? new TimeWindow(actions, start, end, ZoneId.of(zone)) : null;
    }

    private void only(Set<String> fields) {
        if (!fields.containsAll(config.propertyNames())) {
            problems.put("config", "This kind of policy only has: "
                    + String.join(", ", fields.stream().sorted().toList()));
        }
    }

    /** A list of different names, at least one. */
    private Set<String> names(String field, String whenEmpty) {
        Set<String> names = new LinkedHashSet<>();
        JsonNode list = config.get(field);
        if (list == null || !list.isArray() || list.isEmpty()) {
            problems.put(field, whenEmpty);
            return names;
        }
        for (JsonNode name : list) {
            if (!name.isString() || !names.add(name.asString()) || names.size() > MAX_NAMES) {
                problems.put(field, "This must be a list of different names");
                return Set.of();
            }
        }
        return names;
    }

    private LocalTime time(String field) {
        String value = text(field);
        if (value == null || !TIME.matcher(value).matches()) {
            problems.put(field, "Use a time like 08:00");
            return null;
        }
        return LocalTime.parse(value);
    }

    private String text(String field) {
        JsonNode value = config.get(field);
        return value != null && value.isString() ? value.asString() : null;
    }
}
