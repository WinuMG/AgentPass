package lk.agentpass.ciba;

import java.util.UUID;
import lk.agentpass.authn.AccountActivity;
import lk.agentpass.consents.ConsentQueries;
import org.springframework.stereotype.Component;

/**
 * The Account page's overview numbers, counted exactly the way the Connected agents and Approvals pages list them.
 */
@Component
class AccountActivityCounts implements AccountActivity {

    private final ConsentQueries consents;
    private final CibaRequests requests;
    private final ApprovalValidity validity;

    AccountActivityCounts(ConsentQueries consents, CibaRequests requests, ApprovalValidity validity) {
        this.consents = consents;
        this.requests = requests;
        this.validity = validity;
    }

    @Override
    public int connectedAgents(UUID userId) {
        return consents.connectedAgents(userId).size();
    }

    @Override
    public int approvalsWaiting(UUID userId) {
        return (int) requests.pendingFor(userId).stream().filter(validity::stillValid).count();
    }
}
