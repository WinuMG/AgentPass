package lk.agentpass.oauth;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.oauth.ClientAuthentication.Authenticated;
import lk.agentpass.oauth.ClientAuthentication.Failed;
import org.springframework.stereotype.Component;
import org.springframework.util.MultiValueMap;

/**
 * Checks who is calling the token endpoint (RFC 6749, Section 2.3): HTTP Basic or {@code client_secret} in the form
 * for confidential clients, {@code client_id} alone for public clients.
 *
 * <p>An unknown client and a wrong secret get the same answer and cost the same work (one SHA-256 and one
 * constant-time compare), so neither the answer nor the timing shows which client ids exist.
 */
@Component
public class ClientAuthenticator {

    static final String BAD_CLIENT = "Client authentication failed";

    private static final int MAX_CLIENT_ID_LENGTH = 100;
    private static final String BASIC_PREFIX = "Basic ";
    private static final byte[] DUMMY_HASH =
            ClientSecrets.hash(UUID.randomUUID().toString()).getBytes(StandardCharsets.US_ASCII);

    private final ClientRepository clients;
    private final AgentAccess agents;

    public ClientAuthenticator(ClientRepository clients, AgentAccess agents) {
        this.clients = clients;
        this.agents = agents;
    }

    /**
     * @param authorizationHeader the {@code Authorization} header, or {@code null}
     * @param form                the request's form parameters
     */
    public ClientAuthentication authenticate(String authorizationHeader, MultiValueMap<String, String> form) {
        String formId = form.getFirst("client_id");
        String formSecret = form.getFirst("client_secret");

        String clientId;
        String secret;
        boolean basic = authorizationHeader != null;
        if (basic) {
            if (!authorizationHeader.regionMatches(true, 0, BASIC_PREFIX, 0, BASIC_PREFIX.length())) {
                return new Failed("invalid_client", "Unsupported client authentication method", true);
            }
            Optional<String[]> credentials = parseBasic(authorizationHeader.substring(BASIC_PREFIX.length()));
            if (credentials.isEmpty()) {
                return failed(true);
            }
            clientId = credentials.get()[0];
            secret = credentials.get()[1];
            // RFC 6749, Section 2.3: one authentication method per request.
            if (formSecret != null || (formId != null && !formId.equals(clientId))) {
                return new Failed("invalid_request", "Use only one client authentication method", true);
            }
        } else {
            clientId = formId;
            secret = formSecret;
        }

        Optional<Client> client = clientId == null || clientId.isBlank() || clientId.length() > MAX_CLIENT_ID_LENGTH
                ? Optional.empty()
                : clients.findById(clientId);

        if (client.isPresent() && !client.get().isConfidential()) {
            // A public client cannot keep a secret, so one that sends a secret is misconfigured or not the client.
            return secret == null ? new Authenticated(client.get()) : failed(basic);
        }

        byte[] expected = client.map(c -> c.getSecretHash().getBytes(StandardCharsets.US_ASCII)).orElse(DUMMY_HASH);
        byte[] given = ClientSecrets.hash(secret == null ? "" : secret).getBytes(StandardCharsets.US_ASCII);
        boolean matches = MessageDigest.isEqual(given, expected);
        if (client.isEmpty() || secret == null || !matches) {
            return failed(basic);
        }
        // A suspended, revoked or expired agent (or one whose owner is disabled) is refused with exactly the answer
        // a wrong secret gets, so a caller learns nothing about the agent's state.
        if (agents.isBlocked(client.get().getId())) {
            return failed(basic);
        }
        return new Authenticated(client.get());
    }

    /**
     * {@code Base64(urlencode(id) ":" urlencode(secret))}; split at the first colon, since an encoded id has none.
     */
    static Optional<String[]> parseBasic(String encoded) {
        try {
            String decoded = new String(Base64.getDecoder().decode(encoded.strip()), StandardCharsets.UTF_8);
            int colon = decoded.indexOf(':');
            if (colon < 0) {
                return Optional.empty();
            }
            return Optional.of(new String[] {
                URLDecoder.decode(decoded.substring(0, colon), StandardCharsets.UTF_8),
                URLDecoder.decode(decoded.substring(colon + 1), StandardCharsets.UTF_8)
            });
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static Failed failed(boolean usedBasic) {
        return new Failed("invalid_client", BAD_CLIENT, usedBasic);
    }
}
