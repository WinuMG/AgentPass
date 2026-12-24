package lk.agentpass.oauth;

import java.util.Set;
import lk.agentpass.config.AgentPassProperties;
import lk.agentpass.config.ResourceServers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The APIs (resource servers such as the MediBot MCP server) that AgentPass trusts to call it back: listed in
 * {@code agentpass.introspection-clients} and confidential, so they prove who they are with a secret. Only they may
 * ask {@code /introspect} who a token belongs to and report tool calls to {@code /audit/events}.
 */
@Component
public class TrustedApis {

    private static final Logger LOG = LoggerFactory.getLogger(TrustedApis.class);

    private final Set<String> clientIds;
    private final ResourceServers apis;

    public TrustedApis(AgentPassProperties properties, ResourceServers apis) {
        this.clientIds = Set.copyOf(properties.introspectionClients());
        this.apis = apis;
        for (ResourceServers.Api api : apis.resources()) {
            if (api.clientId() != null && !clientIds.contains(api.clientId())) {
                // Nobody could ever use a payment token there: better not to start than to fail every payment.
                throw new IllegalArgumentException("agentpass.resources: " + api.uri() + " belongs to client "
                        + api.clientId() + ", which is not in agentpass.introspection-clients");
            }
            if (api.clientId() == null && clientIds.size() > 1) {
                LOG.warn("agentpass.resources: {} names no client-id, so any of the {} trusted APIs can use up its"
                        + " single-use tokens", api.uri(), clientIds.size());
            }
        }
    }

    /** True for an authenticated client that is one of the trusted APIs. */
    public boolean isTrusted(Client client) {
        return client.isConfidential() && clientIds.contains(client.getId());
    }

    /**
     * True when this trusted API may use up the token: the token is for this API itself, or its owner is not set
     * ({@code client-id} in {@code agentpass.resources}).
     */
    public boolean mayUseUp(Client client, VerifiedAccessToken token) {
        return apis.mayUseUp(client.getId(), token.audience());
    }
}
