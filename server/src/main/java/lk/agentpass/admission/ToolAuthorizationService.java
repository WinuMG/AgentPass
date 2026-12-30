package lk.agentpass.admission;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.admission.ToolDecision.Outcome;
import lk.agentpass.agents.Agent;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.agents.AgentRules;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditResult;
import lk.agentpass.audit.AuditService;
import lk.agentpass.ciba.ApprovalDetails;
import lk.agentpass.config.ResourceServers;
import lk.agentpass.config.ResourceServers.Api;
import lk.agentpass.oauth.AccessTokenVerification.Rejected;
import lk.agentpass.oauth.AccessTokenVerification.Verified;
import lk.agentpass.oauth.Client;
import lk.agentpass.oauth.LiveAccessTokens;
import lk.agentpass.oauth.TrustedApis;
import lk.agentpass.oauth.UsedTokens;
import lk.agentpass.oauth.VerifiedAccessToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Decides whether a tool may act now (ADR 0007). In this order:
 * <ol>
 *   <li>the token is good this moment: genuine, not cancelled, consent in force, person and agent active;</li>
 *   <li>it is for the API that asks, that API has the tool, and the token has the tool's scope;</li>
 *   <li>a risky scope needs a person's approval: a single-use token, for exactly this action;</li>
 *   <li>the approval is used up: from now on it is worth nothing, whatever happens next;</li>
 *   <li>the decision is in the audit log.</li>
 * </ol>
 * Any error on the way (PostgreSQL or Redis does not answer) is no decision at all, so the tool does not act. An
 * approval that was already used up is then lost and the person must approve again: the safe side.
 */
@Service
public class ToolAuthorizationService {

    static final String TOKEN_INACTIVE = "token_inactive";

    private static final Logger LOG = LoggerFactory.getLogger(ToolAuthorizationService.class);

    private final LiveAccessTokens liveTokens;
    private final AgentAccess agents;
    private final ResourceServers resources;
    private final TrustedApis trustedApis;
    private final UsedTokens usedTokens;
    private final AuditService audit;

    public ToolAuthorizationService(LiveAccessTokens liveTokens, AgentAccess agents, ResourceServers resources,
            TrustedApis trustedApis, UsedTokens usedTokens, AuditService audit) {
        this.liveTokens = liveTokens;
        this.agents = agents;
        this.resources = resources;
        this.trustedApis = trustedApis;
        this.usedTokens = usedTokens;
        this.audit = audit;
    }

    /** @param caller the authenticated client of a trusted API */
    public ToolDecision authorize(Client caller, ToolCall call) {
        return switch (liveTokens.check(call.token())) {
            case Rejected rejected -> refuseDeadToken(caller, call, rejected);
            case Verified verified -> decide(caller, call, verified.token());
        };
    }

    /** The API only learns that the token is no longer good; the audit log says why. */
    private ToolDecision refuseDeadToken(Client caller, ToolCall call, Rejected rejected) {
        VerifiedAccessToken token = rejected.token();
        if (token == null) {
            // Not made by AgentPass, or expired: whom it names proves nothing, so there is no audit row about them.
            LOG.info("{} asked about {} with a token that is not valid", caller.getId(), call.action());
            return new ToolDecision(Outcome.DENIED, TOKEN_INACTIVE, null);
        }
        record(caller, call, token, null, Outcome.DENIED, rejected.reason());
        return new ToolDecision(Outcome.DENIED, TOKEN_INACTIVE, token.jti());
    }

    private ToolDecision decide(Client caller, ToolCall call, VerifiedAccessToken token) {
        Optional<Api> api = token.audience().stream().map(resources::find).flatMap(Optional::stream).findFirst();
        if (api.isEmpty() || !trustedApis.mayUseUp(caller, token)) {
            return answer(caller, call, token, null, Outcome.DENIED, "wrong_audience");
        }
        Optional<String> scope = api.get().scopeOf(call.action());
        if (scope.isEmpty()) {
            return answer(caller, call, token, null, Outcome.DENIED, "unknown_action");
        }
        if (!token.hasScope(scope.get())) {
            return answer(caller, call, token, scope.get(), Outcome.DENIED, "insufficient_scope");
        }
        if (!token.singleUse()) {
            return isRisky(scope.get(), token.clientId())
                    ? answer(caller, call, token, scope.get(), Outcome.APPROVAL_REQUIRED, "risky_scope")
                    : answer(caller, call, token, scope.get(), Outcome.ALLOWED, "allowed");
        }
        // One approval, one action: whatever a single-use token is shown for, it must be for exactly that.
        Optional<String> problem = approvalProblem(call, scope.get(), token);
        if (problem.isPresent()) {
            return answer(caller, call, token, scope.get(), Outcome.DENIED, problem.get());
        }
        if (!usedTokens.useOnce(token.jti(), token.expiresAt())) {
            return answer(caller, call, token, scope.get(), Outcome.DENIED, "approval_used");
        }
        return answer(caller, call, token, scope.get(), Outcome.ALLOWED, "approved");
    }

    /** Payments always, also for an agent registered before that was a rule; and whatever the agent's owner chose. */
    private boolean isRisky(String scope, String clientId) {
        return AgentRules.ALWAYS_RISKY.contains(scope)
                || agents.agentOf(clientId).map(agent -> agent.getRiskyScopes().contains(scope)).orElse(false);
    }

    /** Why this approval is not for this action, or empty when it is. Everything is compared, nothing is assumed. */
    private static Optional<String> approvalProblem(ToolCall call, String scope, VerifiedAccessToken token) {
        if (token.authorizationDetails() == null) {
            return ApprovalDetails.areNeededFor(scope) ? Optional.of("approval_without_details") : Optional.empty();
        }
        Optional<ApprovalDetails> approved = ApprovalDetails.ofClaim(token.authorizationDetails());
        return approved.isPresent() && approved.get().equals(call.operation()) ? Optional.empty()
                : Optional.of("approval_mismatch");
    }

    private ToolDecision answer(Client caller, ToolCall call, VerifiedAccessToken token, String scope, Outcome outcome,
            String reason) {
        record(caller, call, token, scope, outcome, reason);
        return new ToolDecision(outcome, reason, token.jti());
    }

    /** Saved before the answer: a tool never acts without a row that says so. */
    private void record(Client caller, ToolCall call, VerifiedAccessToken token, String scope, Outcome outcome,
            String reason) {
        Map<String, Object> details = new HashMap<>();
        details.put("tool", call.action());
        details.put("reported_by", caller.getId());
        if (outcome != Outcome.ALLOWED) {
            details.put("reason", reason);
        }
        UUID agentId = agents.agentOf(token.clientId()).map(Agent::getId).orElse(null);
        audit.record(AuditEvent.of(switch (outcome) {
            case ALLOWED -> AuditEventType.MCP_ACCESS_GRANTED;
            case DENIED -> AuditEventType.MCP_ACCESS_DENIED;
            case APPROVAL_REQUIRED -> AuditEventType.MCP_APPROVAL_REQUIRED;
        })
                .withUser(personOf(token))
                .withAgent(agentId, token.clientId())
                .withScopes(scope == null ? null : List.of(scope))
                .withResult(outcome == Outcome.ALLOWED ? AuditResult.SUCCESS : AuditResult.DENIED)
                .withDetails(details));
    }

    private static UUID personOf(VerifiedAccessToken token) {
        try {
            return token.isMachine() ? null : UUID.fromString(token.subject());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
