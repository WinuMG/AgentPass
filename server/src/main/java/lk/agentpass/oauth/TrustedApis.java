package lk.agentpass.oauth;

import java.util.Set;
import lk.agentpass.config.AgentPassProperties;
import org.springframework.stereotype.Component;

/**
 * The APIs (resource servers such as the MediBot MCP server) that AgentPass trusts to call it back: listed in
 * {@code agentpass.introspection-clients} and confidential, so they prove who they are with a secret. Only they may
 * ask {@code /introspect} who a token belongs to and report blocked attempts to {@code /audit/events}.
 */
@Component
public class TrustedApis {

    private final Set<String> clientIds;

    public TrustedApis(AgentPassProperties properties) {
        this.clientIds = Set.copyOf(properties.introspectionClients());
    }

    /** True for an authenticated client that is one of the trusted APIs. */
    public boolean isTrusted(Client client) {
        return client.isConfidential() && clientIds.contains(client.getId());
    }
}
