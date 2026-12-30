package lk.agentpass.ciba;

import lk.agentpass.agents.AgentAccess;
import lk.agentpass.consents.AgentConsentService;
import org.springframework.stereotype.Component;

/**
 * "Can this approval request still be approved?": its agent may still act and was not
 * suspended since it asked, and the consent it was asked under is
 * still the one in force. One rule for the Approvals page, the approve button and the count on the Account page,
 * so they never disagree.
 */
@Component
class ApprovalValidity {

    private final AgentAccess agents;
    private final AgentConsentService consents;

    ApprovalValidity(AgentAccess agents, AgentConsentService consents) {
        this.agents = agents;
        this.consents = consents;
    }

    boolean stillValid(CibaRequest ticket) {
        boolean agentOk = agents.agentOf(ticket.clientId())
                .filter(agent -> ticket.isFrom(agent) && agents.mayAct(agent)).isPresent();
        boolean consentOk = consents.active(ticket.userId(), ticket.agentId())
                .filter(consent -> consent.getId().equals(ticket.consentId())).isPresent();
        return agentOk && consentOk;
    }
}
