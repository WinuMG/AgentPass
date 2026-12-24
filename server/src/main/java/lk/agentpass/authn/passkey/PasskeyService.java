package lk.agentpass.authn.passkey;

import com.yubico.webauthn.AssertionRequest;
import com.yubico.webauthn.AssertionResult;
import com.yubico.webauthn.FinishAssertionOptions;
import com.yubico.webauthn.FinishRegistrationOptions;
import com.yubico.webauthn.RegistrationResult;
import com.yubico.webauthn.RelyingParty;
import com.yubico.webauthn.StartAssertionOptions;
import com.yubico.webauthn.StartRegistrationOptions;
import com.yubico.webauthn.data.AuthenticatorAssertionResponse;
import com.yubico.webauthn.data.AuthenticatorAttestationResponse;
import com.yubico.webauthn.data.AuthenticatorSelectionCriteria;
import com.yubico.webauthn.data.AuthenticatorTransport;
import com.yubico.webauthn.data.ByteArray;
import com.yubico.webauthn.data.ClientAssertionExtensionOutputs;
import com.yubico.webauthn.data.ClientRegistrationExtensionOutputs;
import com.yubico.webauthn.data.PublicKeyCredential;
import com.yubico.webauthn.data.PublicKeyCredentialCreationOptions;
import com.yubico.webauthn.data.ResidentKeyRequirement;
import com.yubico.webauthn.data.UserIdentity;
import com.yubico.webauthn.data.UserVerificationRequirement;
import com.yubico.webauthn.exception.AssertionFailedException;
import com.yubico.webauthn.exception.RegistrationFailedException;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditService;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.User;
import lk.agentpass.authn.UserRepository;
import lk.agentpass.config.AgentPassProperties;
import lk.agentpass.config.WebAuthnSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The two WebAuthn ceremonies (FR-07): add a passkey to an account, and log in with one.
 *
 * <p>Fixed choices: user verification is required (fingerprint, face or PIN, not just a tap), credentials must be
 * discoverable (login without typing an email), and no attestation is asked for. The device itself and a phone
 * (QR code) are both allowed.
 */
@Service
public class PasskeyService {

    static final String REGISTRATION_PREFIX = "passkey-reg:";
    static final String LOGIN_PREFIX = "passkey-login:";
    static final String CONFIRM_PREFIX = "passkey-confirm:";

    private static final Logger LOG = LoggerFactory.getLogger(PasskeyService.class);
    private static final UUID NO_AAGUID = new UUID(0, 0);

    private final RelyingParty relyingParty;
    private final AuditService audit;
    private final PasskeyRepository passkeys;
    private final UserRepository users;
    private final PasskeyCeremonies ceremonies;
    private final JsonMapper json;
    private final Clock clock;
    private final WebAuthnSettings settings;
    private final TransactionTemplate transaction;

    public PasskeyService(RelyingParty relyingParty, PasskeyRepository passkeys, UserRepository users,
            PasskeyCeremonies ceremonies, JsonMapper json, Clock clock, AgentPassProperties properties,
            AuditService audit, PlatformTransactionManager transactions) {
        this.transaction = new TransactionTemplate(transactions);
        this.relyingParty = relyingParty;
        this.passkeys = passkeys;
        this.users = users;
        this.ceremonies = ceremonies;
        this.json = json;
        this.clock = clock;
        this.settings = properties.webauthn();
        this.audit = audit;
    }

    // Registration

    /** Results of {@link #finishRegistration}. */
    public sealed interface Registration {
        record Registered(Passkey passkey) implements Registration {
        }

        record AlreadyRegistered() implements Registration {
        }

        record TooMany() implements Registration {
        }

        /** The reason is for logs only. */
        record Failed(String reason) implements Registration {
        }
    }

    public boolean hasRoomForAnother(UUID userId) {
        return passkeys.countByUserId(userId) < settings.maxPasskeysPerUser();
    }

    /** Starts adding a passkey to {@code user}'s account; returns the options for the browser. */
    public JsonNode startRegistration(HttpSession session, User user) {
        PublicKeyCredentialCreationOptions request = relyingParty.startRegistration(StartRegistrationOptions.builder()
                .user(UserIdentity.builder()
                        .name(user.getEmail())
                        .displayName(user.getEmail())
                        .id(UserHandles.of(user.getId()))
                        .build())
                .authenticatorSelection(AuthenticatorSelectionCriteria.builder()
                        .residentKey(ResidentKeyRequirement.REQUIRED)
                        .userVerification(UserVerificationRequirement.REQUIRED)
                        .build())
                .timeout(settings.ceremonyTimeout().toMillis())
                .build());
        try {
            String ceremony = json.writeValueAsString(new RegistrationCeremony(user.getId(), request.toJson()));
            ceremonies.start(session, SessionKeys.PASSKEY_REGISTRATION, REGISTRATION_PREFIX, ceremony);
            return browserOptions(request.toCredentialsCreateJson());
        } catch (IOException e) {
            throw new IllegalStateException("Cannot serialise the passkey registration options", e);
        }
    }

    /**
     * Checks the device's answer and saves the passkey. Not {@code @Transactional}: only saving the passkey and its
     * audit row share a transaction. When that one is refused because the same passkey was just added by another
     * request, it is already rolled back here and the answer can still be a normal "already registered".
     *
     * @param name what the user calls it, already checked; {@code null} gives a default name
     */
    public Registration finishRegistration(HttpSession session, UUID userId, String credentialJson, String name) {
        Optional<String> saved = ceremonies.take(session, SessionKeys.PASSKEY_REGISTRATION, REGISTRATION_PREFIX);
        if (saved.isEmpty()) {
            return new Registration.Failed("no registration in progress");
        }
        try {
            RegistrationCeremony ceremony = json.readValue(saved.get(), RegistrationCeremony.class);
            if (!ceremony.userId().equals(userId)) {
                return new Registration.Failed("registration started by another user");
            }
            PublicKeyCredential<AuthenticatorAttestationResponse, ClientRegistrationExtensionOutputs> credential =
                    PublicKeyCredential.parseRegistrationResponseJson(credentialJson);
            if (isRegistered(credential.getId())) {
                return new Registration.AlreadyRegistered();
            }
            if (!hasRoomForAnother(userId)) {
                return new Registration.TooMany();
            }
            RegistrationResult result;
            try {
                result = relyingParty.finishRegistration(FinishRegistrationOptions.builder()
                        .request(PublicKeyCredentialCreationOptions.fromJson(ceremony.request()))
                        .response(credential)
                        .build());
            } catch (RegistrationFailedException e) {
                // The library also refuses a device it knows: another request may have added it since our own check.
                return isRegistered(credential.getId()) ? new Registration.AlreadyRegistered()
                        : new Registration.Failed(e.getMessage());
            }
            Instant now = clock.instant();
            Passkey added = new Passkey(
                    userId,
                    result.getKeyId().getId().getBytes(),
                    result.getPublicKeyCose().getBytes(),
                    result.getSignatureCount(),
                    transports(credential),
                    name != null ? name : "Passkey added " + LocalDate.ofInstant(now, ZoneOffset.UTC),
                    aaguid(result.getAaguid()),
                    result.isBackupEligible(),
                    result.isBackedUp(),
                    result.isUserVerified(),
                    now);
            Passkey passkey = transaction.execute(status -> {
                Passkey row = passkeys.saveAndFlush(added);
                audit.record(AuditEvent.of(AuditEventType.PASSKEY_REGISTERED).withUser(userId)
                        .withDetails(Map.of("name", row.getName())));
                return row;
            });
            LOG.info("Passkey {} added for user {}", passkey.getId(), userId);
            return new Registration.Registered(passkey);
        } catch (DataIntegrityViolationException e) {
            // The same credential id was saved at the same moment by another request.
            return new Registration.AlreadyRegistered();
        } catch (IOException | RuntimeException e) {
            return new Registration.Failed(e.getClass().getSimpleName());
        }
    }

    private boolean isRegistered(ByteArray credentialId) {
        return passkeys.findByCredentialId(credentialId.getBytes()).isPresent();
    }

    // Removal

    /** Results of {@link #delete}. */
    public enum Deletion {
        DELETED,
        NOT_FOUND,
        LAST_LOGIN_METHOD
    }

    /** Removes one of the user's own passkeys, unless it is their only way to log in. */
    @Transactional
    public Deletion delete(User user, UUID passkeyId) {
        // Someone else's passkey looks exactly like one that does not exist.
        Optional<Passkey> passkey = passkeys.findByIdAndUserId(passkeyId, user.getId());
        if (passkey.isEmpty()) {
            return Deletion.NOT_FOUND;
        }
        boolean otherWayIn = user.getPasswordHash() != null || passkeys.countByUserId(user.getId()) > 1;
        if (!otherWayIn) {
            return Deletion.LAST_LOGIN_METHOD;
        }
        passkeys.delete(passkey.get());
        audit.record(AuditEvent.of(AuditEventType.PASSKEY_DELETED).withUser(user.getId())
                .withDetails(Map.of("name", passkey.get().getName())));
        return Deletion.DELETED;
    }

    // Login

    /** Results of {@link #finishLogin}. */
    public sealed interface Login {
        record LoggedIn(UUID userId) implements Login {
        }

        /** The reason is for logs only; the browser always gets the same answer. */
        record Failed(String reason) implements Login {
        }
    }

    /** Starts a login without an email: the device offers the passkeys it has for this site. */
    public JsonNode startLogin(HttpSession session) {
        AssertionRequest request = relyingParty.startAssertion(StartAssertionOptions.builder()
                .userVerification(UserVerificationRequirement.REQUIRED)
                .timeout(settings.ceremonyTimeout().toMillis())
                .build());
        try {
            ceremonies.start(session, SessionKeys.PASSKEY_LOGIN, LOGIN_PREFIX, request.toJson());
            return browserOptions(request.toCredentialsGetJson());
        } catch (IOException e) {
            throw new IllegalStateException("Cannot serialise the passkey login options", e);
        }
    }

    /** Checks the device's signature; on success records the use and returns who logged in. */
    @Transactional
    public Login finishLogin(HttpSession session, String credentialJson) {
        return finishAssertion(session, SessionKeys.PASSKEY_LOGIN, LOGIN_PREFIX, credentialJson);
    }

    // Confirming who you are (a logged-in user, before a risky approval)

    /**
     * Starts a check that the logged-in user is at the device: only this user's passkeys are offered.
     *
     * @return the options for {@code navigator.credentials.get}, or empty when the user has no passkey
     */
    public Optional<JsonNode> startConfirm(HttpSession session, UUID userId) {
        if (passkeys.countByUserId(userId) == 0) {
            return Optional.empty();
        }
        AssertionRequest request = relyingParty.startAssertion(StartAssertionOptions.builder()
                .userHandle(UserHandles.of(userId))
                .userVerification(UserVerificationRequirement.REQUIRED)
                .timeout(settings.ceremonyTimeout().toMillis())
                .build());
        try {
            ceremonies.start(session, SessionKeys.PASSKEY_CONFIRM, CONFIRM_PREFIX, request.toJson());
            return Optional.of(browserOptions(request.toCredentialsGetJson()));
        } catch (IOException e) {
            throw new IllegalStateException("Cannot serialise the passkey confirm options", e);
        }
    }

    /**
     * Checks the device's signature like a login, but changes nothing about the session: it only says whether a
     * passkey of {@code userId} itself answered (a passkey of any other account never confirms).
     */
    @Transactional
    public boolean finishConfirm(HttpSession session, UUID userId, String credentialJson) {
        return finishAssertion(session, SessionKeys.PASSKEY_CONFIRM, CONFIRM_PREFIX, credentialJson)
                instanceof Login.LoggedIn confirmed && confirmed.userId().equals(userId);
    }

    private Login finishAssertion(HttpSession session, String sessionKey, String prefix, String credentialJson) {
        Optional<String> saved = ceremonies.take(session, sessionKey, prefix);
        if (saved.isEmpty()) {
            return new Login.Failed("no ceremony in progress");
        }
        PublicKeyCredential<AuthenticatorAssertionResponse, ClientAssertionExtensionOutputs> credential;
        try {
            credential = PublicKeyCredential.parseAssertionResponseJson(credentialJson);
        } catch (IOException | RuntimeException e) {
            return new Login.Failed("unreadable credential");
        }
        AssertionResult result;
        try {
            result = relyingParty.finishAssertion(FinishAssertionOptions.builder()
                    .request(AssertionRequest.fromJson(saved.get()))
                    .response(credential)
                    .build());
        } catch (AssertionFailedException e) {
            if (e.getMessage() != null && e.getMessage().contains("ignature counter")) {
                // The counter went backwards: possibly a copied authenticator. The login is refused.
                passkeys.findByCredentialId(credential.getId().getBytes()).ifPresent(passkey ->
                        LOG.warn("Passkey {} of user {} sent a signature counter that did not increase",
                                passkey.getId(), passkey.getUserId()));
            }
            return new Login.Failed("assertion failed");
        } catch (IOException | RuntimeException e) {
            return new Login.Failed(e.getClass().getSimpleName());
        }
        if (!result.isSuccess()) {
            return new Login.Failed("assertion not successful");
        }
        Optional<UUID> userId = UserHandles.userId(result.getCredential().getUserHandle())
                .filter(users::existsByIdAndDisabledFalse);
        Optional<Passkey> passkey = passkeys.findByCredentialId(result.getCredentialId().getBytes());
        if (userId.isEmpty() || passkey.isEmpty() || !passkey.get().getUserId().equals(userId.get())) {
            return new Login.Failed("unknown user or passkey");
        }
        passkey.get().recordUse(result.getSignatureCount(), result.isBackedUp(), clock.instant());
        return new Login.LoggedIn(userId.get());
    }

    /** Yubico wraps the options as {@code {"publicKey": {...}}}; the browser's parse function wants the inside. */
    private JsonNode browserOptions(String credentialsJson) {
        return json.readTree(credentialsJson).get("publicKey");
    }

    private static List<String> transports(
            PublicKeyCredential<AuthenticatorAttestationResponse, ClientRegistrationExtensionOutputs> credential) {
        return credential.getResponse().getTransports().stream().map(AuthenticatorTransport::getId).sorted()
                .toList();
    }

    private static UUID aaguid(ByteArray aaguid) {
        if (aaguid == null || aaguid.size() != 16) {
            return null;
        }
        ByteBuffer bytes = ByteBuffer.wrap(aaguid.getBytes());
        UUID uuid = new UUID(bytes.getLong(), bytes.getLong());
        return NO_AAGUID.equals(uuid) ? null : uuid;
    }

    /** What is kept in Redis between start and finish of a registration. */
    record RegistrationCeremony(UUID userId, String request) {
    }
}
