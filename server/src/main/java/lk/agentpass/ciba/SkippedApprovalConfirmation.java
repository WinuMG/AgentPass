package lk.agentpass.ciba;

import jakarta.servlet.http.HttpSession;
import java.net.URI;
import java.util.Set;
import lk.agentpass.config.AgentPassProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * The {@code e2e} profile ONLY (Day 47): approving a risky action needs no passkey, so the end-to-end test
 * ({@code tests/e2e}) can run the whole MediBot story with no phone and no person.
 *
 * <p>This turns off a security check, so it guards itself: the server refuses to start with it unless its issuer
 * is on this computer ({@code localhost} or {@code 127.0.0.1}), and it says so loudly in the log. Every approval
 * it lets through is audited with {@code method = "none (e2e profile)"}.
 */
@Component
@Profile(SkippedApprovalConfirmation.PROFILE)
class SkippedApprovalConfirmation implements ApprovalConfirmation {

    static final String PROFILE = "e2e";

    static final String METHOD = "none (e2e profile)";

    private static final Logger LOG = LoggerFactory.getLogger(SkippedApprovalConfirmation.class);

    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

    SkippedApprovalConfirmation(AgentPassProperties properties) {
        requireLocal(properties.issuer());
        LOG.warn("The '{}' profile is on: approvals need NO passkey. For automated tests on this computer only;"
                + " never run it anywhere else.", PROFILE);
    }

    static void requireLocal(String issuer) {
        String host = URI.create(issuer).getHost();
        if (host == null || !LOCAL_HOSTS.contains(host)) {
            throw new IllegalStateException("The '" + PROFILE + "' profile skips the passkey check on approvals and"
                    + " may only run with a local issuer (localhost or 127.0.0.1), not " + issuer);
        }
    }

    @Override
    public boolean use(HttpSession session) {
        return true;
    }

    @Override
    public String method() {
        return METHOD;
    }
}
