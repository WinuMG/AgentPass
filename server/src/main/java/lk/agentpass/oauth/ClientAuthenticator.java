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
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Checks who is calling the token endpoint (RFC 6749, Section 2.3): HTTP Basic or {@code client_secret} in the form
 * for confidential clients, {@code client_id} alone for public clients.
 *
 * <p>An unknown client and a wrong secret get the same answer and cost the same work (one SHA-256 and one
 * constant-time compare), so neither the answer nor the timing shows which client ids exist.
 *
 * <p>Failed logins are counted per caller address ({@link ClientAuthLimiter}). Past the limit a refusal from that
 * address is a 429 instead of a 401, but the right secret still works: many apps can share one address (a company
 * network, an ingress that is not listed as a trusted proxy), and one of them must not be able to lock out the rest.
 */
@Component
public class ClientAuthenticator {

    static final String BAD_CLIENT = "Client authentication failed";
    static final String TOO_MANY = "Too many failed client logins from this address; try again later";

    private static final int MAX_CLIENT_ID_LENGTH = 100;
    private static final String BASIC_PREFIX = "Basic ";
    private static final byte[] DUMMY_HASH =
            ClientSecrets.hash(UUID.randomUUID().toString()).getBytes(StandardCharsets.US_ASCII);

    private final ClientCache clients;
    private final AgentAccess agents;
    private final ClientAuthLimiter limiter;

    public ClientAuthenticator(ClientCache clients, AgentAccess agents, ClientAuthLimiter limiter) {
        this.clients = clients;
        this.agents = agents;
        this.limiter = limiter;
    }

    /**
     * @param authorizationHeader the {@code Authorization} header, or {@code null}
     * @param form                the request's form parameters
     */
    public ClientAuthentication authenticate(String authorizationHeader, MultiValueMap<String, String> form) {
        String ip = currentRequestIp();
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
                return wrongCredentials(true, ip);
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
                : clients.find(clientId);

        if (client.isPresent() && !client.get().isConfidential()) {
            // A public client cannot keep a secret, so one that sends a secret is misconfigured or not the client.
            return secret == null ? new Authenticated(client.get()) : wrongCredentials(basic, ip);
        }

        byte[] expected = client.map(c -> c.getSecretHash().getBytes(StandardCharsets.US_ASCII)).orElse(DUMMY_HASH);
        byte[] given = ClientSecrets.hash(secret == null ? "" : secret).getBytes(StandardCharsets.US_ASCII);
        boolean matches = MessageDigest.isEqual(given, expected);
        if (client.isEmpty() || secret == null || !matches) {
            return wrongCredentials(basic, ip);
        }
        // A suspended, revoked or expired agent (or one whose owner is disabled) is refused with exactly the answer
        // a wrong secret gets, so a caller learns nothing about the agent's state.
        // Not counted: a suspended agent that keeps retrying is not guessing.
        if (agents.isBlocked(client.get().getId())) {
            return refused(basic, limiter.isBlocked(ip));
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

    /** The address of the request being served (behind a trusted proxy, the client's), or null outside one. */
    private static String currentRequestIp() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            return attributes.getRequest().getRemoteAddr();
        }
        return null;
    }

    /** Counts the failure, until the address is past the limit: from then on it costs no Redis call. */
    private Failed wrongCredentials(boolean usedBasic, String ip) {
        boolean tooMany = limiter.isBlocked(ip);
        if (!tooMany) {
            limiter.recordFailure(ip);
        }
        return refused(usedBasic, tooMany);
    }

    private static Failed refused(boolean usedBasic, boolean tooMany) {
        return new Failed("invalid_client", tooMany ? TOO_MANY : BAD_CLIENT, usedBasic, tooMany);
    }
}
