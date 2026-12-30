package lk.agentpass.oauth;

import java.util.UUID;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.authn.AccountStatus;
import lk.agentpass.oauth.AccessTokenVerification.Rejected;
import lk.agentpass.oauth.AccessTokenVerification.Verified;
import org.springframework.stereotype.Component;

/**
 * "Is this token still good right now?" for the APIs that ask ({@code /introspect} and the check before every tool):
 * the {@link AccessTokenVerifier} rules, and the person's account is active, and the agent may act.
 */
@Component
public class LiveAccessTokens {

    private final AccessTokenVerifier verifier;
    private final AccountStatus accounts;
    private final AgentAccess agents;

    public LiveAccessTokens(AccessTokenVerifier verifier, AccountStatus accounts, AgentAccess agents) {
        this.verifier = verifier;
        this.accounts = accounts;
        this.agents = agents;
    }

    public AccessTokenVerification check(String token) {
        AccessTokenVerification result = verifier.verify(token);
        if (!(result instanceof Verified verified)) {
            return result;
        }
        if (!personIsActive(verified.token())) {
            return new Rejected("account_not_active", verified.token());
        }
        if (agents.isBlocked(verified.token().clientId())) {
            return new Rejected("agent_not_active", verified.token());
        }
        return result;
    }

    /**
     * A user's token stops working when the account is disabled or deleted. A machine token (client credentials:
     * {@code sub} is the client itself) has no user to look up.
     */
    private boolean personIsActive(VerifiedAccessToken token) {
        if (token.isMachine()) {
            return true;
        }
        try {
            return accounts.isActive(UUID.fromString(token.subject()));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
