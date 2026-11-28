package lk.agentpass.agents;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import java.util.Arrays;

/**
 * What an admin set ({@code agents.status}). "Expired" is never stored: it follows from {@code expires_at}, see
 * {@link Agent#isUsable}.
 */
public enum AgentStatus {

    ACTIVE("active"),
    SUSPENDED("suspended"),
    /** Final: a revoked agent never becomes active again. */
    REVOKED("revoked");

    private final String value;

    AgentStatus(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    static AgentStatus of(String value) {
        return Arrays.stream(values()).filter(status -> status.value.equals(value)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown agent status " + value));
    }

    /** Stores the lower-case words the database CHECK allows. */
    @Converter
    static class Column implements AttributeConverter<AgentStatus, String> {

        @Override
        public String convertToDatabaseColumn(AgentStatus status) {
            return status == null ? null : status.value;
        }

        @Override
        public AgentStatus convertToEntityAttribute(String value) {
            return value == null ? null : of(value);
        }
    }
}
