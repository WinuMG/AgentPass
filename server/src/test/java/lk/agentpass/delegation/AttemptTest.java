package lk.agentpass.delegation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditResult;
import lk.agentpass.oauth.ScopeDescriptions;
import org.junit.jupiter.api.Test;

/** What a refused Token Exchange or CIBA request leaves in the audit log. */
class AttemptTest {

    @Test
    void aRefusalNeverWritesTheCallersOwnText() {
        Attempt attempt = Attempt.by("some-client",
                ScopeDescriptions.split("doctors:read <script>alert(1)</script>"), "203.0.113.9");

        AuditEvent row = attempt.refused(AuditEventType.TOKEN_EXCHANGE_DENIED, AuditResult.DENIED, "invalid_scope",
                "unknown_scope");

        assertThat(row.scopes()).containsExactly("doctors:read");
        assertThat(row.details()).isEqualTo(Map.of("error", "invalid_scope", "reason", "unknown_scope"));
    }

    @Test
    void aRefusalNamesTheUserAndTheApiOnceTheyAreKnown() {
        UUID user = UUID.randomUUID();
        Attempt attempt = Attempt.by("some-client", ScopeDescriptions.split(null), "203.0.113.9")
                .forResource("https://mcp.medibot.local").forUser(user);

        AuditEvent row = attempt.refused(AuditEventType.CIBA_REQUEST_DENIED, AuditResult.DENIED, "unknown_user_id",
                "no_consent");

        assertThat(row.userId()).isEqualTo(user);
        assertThat(row.details()).containsEntry("resource", "https://mcp.medibot.local");
    }
}
