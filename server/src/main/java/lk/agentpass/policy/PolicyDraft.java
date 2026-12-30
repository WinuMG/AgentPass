package lk.agentpass.policy;

import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * What an administrator filled in for a policy, not checked yet; any field may be missing.
 *
 * @param appliesToAll for every agent; {@code agentIds} must then be empty
 * @param enabled      a switched off policy is kept but decides nothing
 */
public record PolicyDraft(String name, String type, JsonNode config, Boolean appliesToAll, List<UUID> agentIds,
        Boolean enabled) {
}
