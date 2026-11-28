package lk.agentpass.audit;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/** How an audited event ended ({@code audit_events.result}). */
public enum AuditResult {

    SUCCESS("success"),
    /** Something went wrong for the person themselves: a wrong password or code. */
    FAILURE("failure"),
    /** A rule refused it: an agent asking for more than it may have. */
    DENIED("denied"),
    /** Stopped by a protection: too many attempts, a stolen refresh token used again. */
    BLOCKED("blocked");

    private final String value;

    AuditResult(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static List<String> names() {
        return Arrays.stream(values()).map(AuditResult::value).toList();
    }

    public static Optional<AuditResult> of(String value) {
        return Arrays.stream(values()).filter(result -> result.value.equals(value)).findFirst();
    }
}
