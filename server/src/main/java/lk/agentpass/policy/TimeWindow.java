package lk.agentpass.policy;

import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Set;

/**
 * These actions only between these hours, by the clock of one time zone: from {@code start} (included) until
 * {@code end} (not included). With an end before the start the window passes midnight: 22:00 to 06:00.
 */
public record TimeWindow(Set<String> actions, LocalTime start, LocalTime end, ZoneId timeZone) implements PolicyRule {

    /** @throws IllegalArgumentException when start and end are the same: "always" and "never" would both fit */
    public TimeWindow {
        actions = Set.copyOf(actions);
        if (start.equals(end)) {
            throw new IllegalArgumentException("start and end are the same");
        }
    }

    @Override
    public Effect effectOn(PolicyCall call) {
        return !actions.contains(call.action()) || isOpen(call.at().atZone(timeZone).toLocalTime()) ? Effect.ALLOW
                : Effect.DENY;
    }

    private boolean isOpen(LocalTime now) {
        boolean started = !now.isBefore(start);
        boolean ended = !now.isBefore(end);
        return start.isBefore(end) ? started && !ended : started || !ended;
    }

    @Override
    public String reasonCode() {
        return "policy_time_window";
    }
}
