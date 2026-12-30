package lk.agentpass.admission;

import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.admission.ToolAnswer.TooManyCalls;
import lk.agentpass.admission.ToolDecision.Outcome;
import lk.agentpass.admission.ToolRules.Ruling;
import lk.agentpass.agents.Agent;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.agents.AgentQuota;
import lk.agentpass.agents.AgentQuotas;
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
import lk.agentpass.web.FixedWindowCounter.Window;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Decides whether a tool may act now (ADR 0007). In this order:
 * <ol>
 *   <li>the token is good this moment: genuine, not cancelled, consent in force, person and agent active;</li>
 *   <li>the agent is not over its limit (ADR 0009); every try counts, also one that is refused below;</li>
 *   <li>it is for the API that asks, that API has the tool, and the token has the tool's scope;</li>
 *   <li>the rules ({@link ToolRules}): a policy can forbid it, also with an approval; a risky scope or a policy can
 *       ask for a person's approval;</li>
 *   <li>an approval is a single-use token, and must be for exactly this action;</li>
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
    private final ToolRules rules;
    private final AgentQuotas quotas;
    private final AgentCallCounter calls;
    private final Clock clock;

    /** @param agent the agent behind the token, or {@code null} when the token is not an agent's */
    private record Question(Client caller, ToolCall call, VerifiedAccessToken token, Agent agent) {
    }

    public ToolAuthorizationService(LiveAccessTokens liveTokens, AgentAccess agents, ResourceServers resources,
            TrustedApis trustedApis, UsedTokens usedTokens, AuditService audit, ToolRules rules,
            AgentQuotas quotas, AgentCallCounter calls, Clock clock) {
        this.liveTokens = liveTokens;
        this.agents = agents;
        this.resources = resources;
        this.trustedApis = trustedApis;
        this.usedTokens = usedTokens;
        this.audit = audit;
        this.rules = rules;
        this.quotas = quotas;
        this.calls = calls;
        this.clock = clock;
    }

    /** @param caller the authenticated client of a trusted API */
    public ToolAnswer authorize(Client caller, ToolCall call) {
        return switch (liveTokens.check(call.token())) {
            case Rejected rejected -> refuseDeadToken(caller, call, rejected);
            case Verified verified -> {
                Question question = question(caller, call, verified.token());
                Optional<TooManyCalls> stopped = overLimit(question);
                yield stopped.isPresent() ? stopped.get() : decide(question);
            }
        };
    }

    /**
     * Counts this try, and stops it when the agent has none left. Before anything else is looked at, so an approval is
     * still good a minute later. Only the first call over the limit is written down: an agent in a loop must not fill
     * the audit log.
     */
    private Optional<TooManyCalls> overLimit(Question question) {
        Agent agent = question.agent();
        if (agent == null) {
            return Optional.empty();
        }
        Window tried = calls.count(agent.getId());
        AgentQuota quota = quotas.of(agent.getId());
        if (quota.allows(tried.count())) {
            return Optional.empty();
        }
        if (calls.isFirstOver(agent.getId(), tried)) {
            LOG.warn("Agent {} is over its limit of {} calls a minute", agent.getId(), quota.perMinute());
            audit.record(eventAbout(question, AuditEventType.AGENT_LIMIT_REACHED).withResult(AuditResult.BLOCKED)
                    .withDetails(Map.of("tool", question.call().action(), "reported_by", question.caller().getId(),
                            "per_minute", quota.perMinute())));
        }
        return Optional.of(new TooManyCalls(tried.timeLeft()));
    }

    /** The API only learns that the token is no longer good; the audit log says why. */
    private ToolDecision refuseDeadToken(Client caller, ToolCall call, Rejected rejected) {
        VerifiedAccessToken token = rejected.token();
        if (token == null) {
            // Not made by AgentPass, or expired: whom it names proves nothing, so there is no audit row about them.
            LOG.info("{} asked about {} with a token that is not valid", caller.getId(), call.action());
            return new ToolDecision(Outcome.DENIED, TOKEN_INACTIVE, null);
        }
        // A stopped agent that goes on trying says the same thing again and again: the first rows are enough.
        if (calls.countDeadToken(token.clientId()) <= AgentCallCounter.MAX_DEAD_TOKEN_ROWS) {
            record(question(caller, call, token), null, new Ruling(Outcome.DENIED, rejected.reason(), null));
        }
        return new ToolDecision(Outcome.DENIED, TOKEN_INACTIVE, token.jti());
    }

    private Question question(Client caller, ToolCall call, VerifiedAccessToken token) {
        return new Question(caller, call, token, agents.agentOf(token.clientId()).orElse(null));
    }

    private ToolDecision decide(Question question) {
        VerifiedAccessToken token = question.token();
        String action = question.call().action();
        Optional<Api> api = token.audience().stream().map(resources::find).flatMap(Optional::stream).findFirst();
        if (api.isEmpty() || !trustedApis.mayUseUp(question.caller(), token)) {
            return refuse(question, null, "wrong_audience");
        }
        Optional<String> found = api.get().scopeOf(action);
        if (found.isEmpty()) {
            return refuse(question, null, "unknown_action");
        }
        String scope = found.get();
        if (!token.hasScope(scope)) {
            return refuse(question, scope, "insufficient_scope");
        }
        Ruling ruling = rules.judge(question.agent(), action, scope, clock.instant());
        if (ruling.outcome() == Outcome.DENIED || !token.singleUse()) {
            return answer(question, scope, ruling);
        }
        // One approval, one action: whatever a single-use token is shown for, it must be for exactly that.
        Optional<String> problem = approvalProblem(question.call(), scope, token);
        if (problem.isPresent()) {
            return refuse(question, scope, problem.get());
        }
        if (!usedTokens.useOnce(token.jti(), token.expiresAt())) {
            return refuse(question, scope, "approval_used");
        }
        return answer(question, scope, new Ruling(Outcome.ALLOWED, "approved", null));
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

    private ToolDecision refuse(Question question, String scope, String reason) {
        return answer(question, scope, new Ruling(Outcome.DENIED, reason, null));
    }

    private ToolDecision answer(Question question, String scope, Ruling ruling) {
        record(question, scope, ruling);
        return new ToolDecision(ruling.outcome(), ruling.reasonCode(), question.token().jti());
    }

    /** Saved before the answer: a tool never acts without a row that says so. */
    private void record(Question question, String scope, Ruling ruling) {
        Map<String, Object> details = new HashMap<>();
        details.put("tool", question.call().action());
        details.put("reported_by", question.caller().getId());
        if (ruling.outcome() != Outcome.ALLOWED) {
            details.put("reason", ruling.reasonCode());
        }
        if (ruling.policyId() != null) {
            details.put("policy_id", ruling.policyId().toString());
        }
        audit.record(eventAbout(question, switch (ruling.outcome()) {
            case ALLOWED -> AuditEventType.MCP_ACCESS_GRANTED;
            case DENIED -> AuditEventType.MCP_ACCESS_DENIED;
            case APPROVAL_REQUIRED -> AuditEventType.MCP_APPROVAL_REQUIRED;
        })
                .withScopes(scope == null ? null : List.of(scope))
                .withResult(ruling.outcome() == Outcome.ALLOWED ? AuditResult.SUCCESS : AuditResult.DENIED)
                .withDetails(details));
    }

    private static AuditEvent eventAbout(Question question, AuditEventType type) {
        Agent agent = question.agent();
        return AuditEvent.of(type).withUser(personOf(question.token()))
                .withAgent(agent == null ? null : agent.getId(), question.token().clientId());
    }

    private static UUID personOf(VerifiedAccessToken token) {
        try {
            return token.isMachine() ? null : UUID.fromString(token.subject());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
