package lk.agentpass.authn;

import java.util.UUID;

/**
 * What the Account page sums up about a user's AI agents. Defined here and implemented where agents live
 * ({@code ciba.AccountActivityCounts}), so the account code never depends on the agent packages (which depend on
 * it).
 */
public interface AccountActivity {

    /** Agents the user allowed to act for them, with the permission still in force. */
    int connectedAgents(UUID userId);

    /** Approval requests waiting for the user's answer that can still be approved. */
    int approvalsWaiting(UUID userId);
}
