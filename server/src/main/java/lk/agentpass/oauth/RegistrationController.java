package lk.agentpass.oauth;

import static lk.agentpass.oauth.OAuthResponses.error;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lk.agentpass.admin.ClientRules;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditService;
import lk.agentpass.web.FixedWindowCounter;
import lk.agentpass.web.PlainText;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code POST /register}: an app registers itself without an admin (OAuth Dynamic Client Registration, RFC 7591;
 * FR-14). This is how MCP clients get a {@code client_id} from an authorization server they have never met.
 *
 * <p>Nobody has checked who is registering, so a self-registered app gets less than an admin-added one:
 * <ul>
 *   <li>only the code flow ({@code authorization_code}, optionally {@code refresh_token}), always with PKCE, and
 *       never {@code client_credentials}, Token Exchange or CIBA: no machine or agent identity without an
 *       admin;</li>
 *   <li>only the low-risk scopes in {@link #SCOPES}, never payments, orders or medical records;</li>
 *   <li>redirect URIs follow the same rule as admin-added apps ({@link ClientRules#redirectUriProblem});</li>
 *   <li>its name is {@link PlainText}: it is shown on the consent page, next to a warning that the app registered
 *       itself;</li>
 *   <li>at most {@value #MAX_PER_HOUR} registration requests per IP address per hour (429).</li>
 * </ul>
 * Errors follow RFC 7591, Section 3.2.2: {@code invalid_redirect_uri} or {@code invalid_client_metadata}. Unknown
 * fields are ignored (Section 2); fields that would change how the client authenticates but are not supported
 * ({@code jwks}, {@code jwks_uri}, {@code software_statement}) are refused. Admins see these apps on the Apps page
 * and can delete them; client management by the app itself (RFC 7592) is not offered.
 */
@RestController
public class RegistrationController {

    /** The scopes a self-registered app may ask for. */
    public static final List<String> SCOPES = List.of("openid", "profile", "email", "doctors:read",
            "appointments:book");
    static final int MAX_PER_HOUR = 10;
    static final int MAX_NAME_LENGTH = 100;
    static final int MAX_BODY_LENGTH = 16 * 1024;
    /** The {@code clients.registered_ip} column (V10); a longer address (an IPv6 zone) is not stored. */
    static final int MAX_IP_LENGTH = 45;
    static final String AUTH_NONE = "none";
    static final String AUTH_BASIC = "client_secret_basic";
    static final String AUTH_POST = "client_secret_post";

    private static final List<String> GRANTS = List.of(GrantTypes.AUTHORIZATION_CODE, GrantTypes.REFRESH_TOKEN);
    private static final Set<String> UNSUPPORTED_FIELDS = Set.of("jwks", "jwks_uri", "software_statement");
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");
    private static final char[] BASE32 = "abcdefghijklmnopqrstuvwxyz234567".toCharArray();
    private static final int ID_CHARS = 20;
    private static final int SECRET_BYTES = 32;

    private final ClientRepository clients;
    private final FixedWindowCounter counters;
    private final AuditService audit;
    private final JsonMapper json;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public RegistrationController(ClientRepository clients, FixedWindowCounter counters, AuditService audit,
            JsonMapper json, Clock clock) {
        this.clients = clients;
        this.counters = counters;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    @Transactional
    @PostMapping(path = "/register", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> register(@RequestBody(required = false) String body, HttpServletRequest request) {
        String ip = request.getRemoteAddr();
        // Every attempt counts, good or bad: the limit is on asking, not only on succeeding.
        if (counters.increment("register:ip:" + ip, Duration.ofHours(1)) > MAX_PER_HOUR) {
            return error(HttpStatus.TOO_MANY_REQUESTS, "rate_limited",
                    "Too many registrations from this address; try again later");
        }
        if (body == null || body.isBlank() || body.length() > MAX_BODY_LENGTH) {
            return metadata("The body must be a JSON object of at most 16 KB");
        }
        JsonNode metadata;
        try {
            metadata = json.readTree(body);
        } catch (JacksonException e) {
            return metadata("The body is not valid JSON");
        }
        if (metadata == null || !metadata.isObject()) {
            return metadata("The body must be a JSON object");
        }
        try {
            return register(metadata, ip);
        } catch (BadMetadata e) {
            return metadata(e.getMessage());
        }
    }

    private ResponseEntity<?> register(JsonNode metadata, String ip) {
        for (String field : UNSUPPORTED_FIELDS) {
            if (present(metadata, field)) {
                return metadata(field + " is not supported");
            }
        }

        // The name users will see
        Optional<String> rawName = text(metadata, "client_name");
        if (rawName.isEmpty()) {
            return metadata("client_name is required");
        }
        Optional<String> name = PlainText.check(rawName.get(), MAX_NAME_LENGTH);
        if (name.isEmpty()) {
            return metadata("client_name may have at most " + MAX_NAME_LENGTH
                    + " letters, digits, spaces and simple punctuation");
        }

        // How it logs users in
        Optional<List<String>> grants = list(metadata, "grant_types", List.of(GrantTypes.AUTHORIZATION_CODE));
        if (grants.isEmpty() || grants.get().isEmpty() || !GRANTS.containsAll(grants.get())) {
            return metadata("grant_types may only be authorization_code and refresh_token");
        }
        if (!grants.get().contains(GrantTypes.AUTHORIZATION_CODE)) {
            return metadata("refresh_token needs authorization_code");
        }
        List<String> grantTypes = List.copyOf(new LinkedHashSet<>(grants.get()));
        Optional<List<String>> responseTypes = list(metadata, "response_types", List.of("code"));
        if (responseTypes.isEmpty() || !responseTypes.get().equals(List.of("code"))) {
            return metadata("response_types may only be code");
        }
        Optional<String> authMethod = text(metadata, "token_endpoint_auth_method").or(() -> Optional.of(AUTH_NONE));
        if (!Set.of(AUTH_NONE, AUTH_BASIC, AUTH_POST).contains(authMethod.get())) {
            return metadata("token_endpoint_auth_method must be none, client_secret_basic or client_secret_post");
        }
        String applicationType = text(metadata, "application_type").orElse("web");
        if (!"web".equals(applicationType) && !"native".equals(applicationType)) {
            return metadata("application_type must be web or native");
        }

        // Where it may send users back
        Optional<List<String>> redirectUris = list(metadata, "redirect_uris", List.of());
        if (redirectUris.isEmpty() || redirectUris.get().isEmpty()) {
            return redirect("redirect_uris must list at least one URI");
        }
        if (redirectUris.get().size() > ClientRules.MAX_REDIRECT_URIS) {
            return redirect("At most " + ClientRules.MAX_REDIRECT_URIS + " redirect_uris");
        }
        if (new LinkedHashSet<>(redirectUris.get()).size() != redirectUris.get().size()) {
            return redirect("redirect_uris has duplicates");
        }
        for (String uri : redirectUris.get()) {
            String problem = ClientRules.redirectUriProblem(uri);
            if (problem != null) {
                return redirect(problem + ": " + shorten(uri));
            }
            // OpenID Connect Registration: a web app is not on the user's own computer.
            if ("web".equals(applicationType) && LOOPBACK.contains(URI.create(uri).getHost())) {
                return redirect("A web app may not use localhost; register with application_type native");
            }
        }

        // What it may ask users for
        Optional<String> scope = text(metadata, "scope").or(() -> Optional.of(ScopeDescriptions.OPENID));
        List<String> scopes = scope.get().isBlank() ? List.of()
                : List.copyOf(new LinkedHashSet<>(List.of(scope.get().trim().split(" +"))));
        if (scopes.isEmpty()) {
            return metadata("scope must name at least one scope");
        }
        List<String> refused = scopes.stream().filter(wanted -> !SCOPES.contains(wanted)).toList();
        if (!refused.isEmpty()) {
            return metadata("Not available to self-registered apps: " + String.join(" ", refused));
        }

        // Saved
        String clientId = newClientId();
        String secret = AUTH_NONE.equals(authMethod.get()) ? null : newSecret();
        clients.saveAndFlush(Client.selfRegistered(clientId, name.get(),
                secret == null ? null : ClientSecrets.hash(secret), redirectUris.get(), scopes, grantTypes,
                ip.length() <= MAX_IP_LENGTH ? ip : null));
        audit.record(AuditEvent.of(AuditEventType.CLIENT_REGISTERED)
                .withClient(clientId)
                .withScopes(scopes)
                .withIp(ip)
                .withDetails(Map.of("client_name", name.get(), "auth_method", authMethod.get(),
                        "grant_types", String.join(" ", grantTypes))));
        RegistrationResponse answer = new RegistrationResponse(clientId, clock.instant().getEpochSecond(), secret,
                secret == null ? null : 0L, name.get(), redirectUris.get(), grantTypes, List.of("code"),
                authMethod.get(), String.join(" ", scopes), applicationType);
        return OAuthResponses.noStore(ResponseEntity.status(HttpStatus.CREATED)).body(answer);
    }

    /** A text field; empty when absent or null. Something that is there but not text is refused. */
    private static Optional<String> text(JsonNode metadata, String field) {
        JsonNode value = metadata.get(field);
        if (value == null || value.isNull()) {
            return Optional.empty();
        }
        if (!value.isString()) {
            throw new BadMetadata(field + " must be a string");
        }
        return Optional.of(value.asString());
    }

    /** A list of texts, or {@code otherwise} when absent. Anything else is refused. */
    private static Optional<List<String>> list(JsonNode metadata, String field, List<String> otherwise) {
        JsonNode value = metadata.get(field);
        if (value == null || value.isNull()) {
            return Optional.of(otherwise);
        }
        if (!value.isArray() || value.size() > 20) {
            throw new BadMetadata(field + " must be an array of at most 20 strings");
        }
        List<String> items = new ArrayList<>();
        for (JsonNode item : value) {
            if (!item.isString()) {
                throw new BadMetadata(field + " must be an array of strings");
            }
            items.add(item.asString());
        }
        return Optional.of(List.copyOf(items));
    }

    /** Metadata of the wrong shape; answered as {@code invalid_client_metadata}. */
    private static final class BadMetadata extends RuntimeException {

        private static final long serialVersionUID = 1L;

        BadMetadata(String message) {
            super(message, null, false, false);
        }
    }

    private static boolean present(JsonNode metadata, String field) {
        JsonNode value = metadata.get(field);
        return value != null && !value.isNull();
    }

    private static String shorten(String value) {
        return value.length() > 80 ? value.substring(0, 80) + "…" : value;
    }

    private static ResponseEntity<?> metadata(String description) {
        return error(HttpStatus.BAD_REQUEST, "invalid_client_metadata", description);
    }

    private static ResponseEntity<?> redirect(String description) {
        return error(HttpStatus.BAD_REQUEST, "invalid_redirect_uri", description);
    }

    /** {@code dyn-} and 20 random base32 letters (100 bits): never guessed, never an agent's id. */
    private String newClientId() {
        while (true) {
            StringBuilder id = new StringBuilder(ClientRules.DYNAMIC_ID_PREFIX);
            for (int i = 0; i < ID_CHARS; i++) {
                id.append(BASE32[random.nextInt(BASE32.length)]);
            }
            if (!clients.existsById(id.toString())) {
                return id.toString();
            }
        }
    }

    private String newSecret() {
        byte[] bytes = new byte[SECRET_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** RFC 7591, Section 3.2.1. The secret appears here once and is stored only as a hash. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record RegistrationResponse(
            @JsonProperty("client_id") String clientId,
            @JsonProperty("client_id_issued_at") long clientIdIssuedAt,
            @JsonProperty("client_secret") String clientSecret,
            @JsonProperty("client_secret_expires_at") Long clientSecretExpiresAt,
            @JsonProperty("client_name") String clientName,
            @JsonProperty("redirect_uris") List<String> redirectUris,
            @JsonProperty("grant_types") List<String> grantTypes,
            @JsonProperty("response_types") List<String> responseTypes,
            @JsonProperty("token_endpoint_auth_method") String tokenEndpointAuthMethod,
            @JsonProperty("scope") String scope,
            @JsonProperty("application_type") String applicationType) {

        @Override
        public String toString() {
            return "RegistrationResponse[" + clientId + "]";
        }
    }
}
