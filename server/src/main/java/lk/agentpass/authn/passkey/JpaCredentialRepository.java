package lk.agentpass.authn.passkey;

import com.yubico.webauthn.CredentialRepository;
import com.yubico.webauthn.RegisteredCredential;
import com.yubico.webauthn.data.AuthenticatorTransport;
import com.yubico.webauthn.data.ByteArray;
import com.yubico.webauthn.data.PublicKeyCredentialDescriptor;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lk.agentpass.authn.EmailAddress;
import lk.agentpass.authn.User;
import lk.agentpass.authn.UserRepository;
import org.springframework.stereotype.Component;

/**
 * Connects the Yubico library to the {@code passkeys} table.
 *
 * <p>Yubico calls the account key a "username" and always takes it from {@code UserIdentity.name}, which is also
 * what the device shows in its passkey picker; so the "username" here is the account's normalised email. The user
 * handle (16-byte UUID, see {@link UserHandles}) is what identifies the account at login.
 */
@Component
public class JpaCredentialRepository implements CredentialRepository {

    private final PasskeyRepository passkeys;
    private final UserRepository users;

    public JpaCredentialRepository(PasskeyRepository passkeys, UserRepository users) {
        this.passkeys = passkeys;
        this.users = users;
    }

    /** The user's passkeys, sent as {@code excludeCredentials} so a device is not registered twice. */
    @Override
    public Set<PublicKeyCredentialDescriptor> getCredentialIdsForUsername(String username) {
        return userByUsername(username)
                .map(user -> passkeys.findByUserIdOrderByCreatedAt(user.getId()).stream()
                        .map(JpaCredentialRepository::descriptor)
                        .collect(Collectors.toUnmodifiableSet()))
                .orElse(Set.of());
    }

    @Override
    public Optional<ByteArray> getUserHandleForUsername(String username) {
        return userByUsername(username).map(user -> UserHandles.of(user.getId()));
    }

    @Override
    public Optional<String> getUsernameForUserHandle(ByteArray userHandle) {
        return UserHandles.userId(userHandle).flatMap(users::findById).map(User::getEmail);
    }

    /** The credential only when it belongs to exactly this user handle. */
    @Override
    public Optional<RegisteredCredential> lookup(ByteArray credentialId, ByteArray userHandle) {
        Optional<UUID> userId = UserHandles.userId(userHandle);
        return passkeys.findByCredentialId(credentialId.getBytes())
                .filter(passkey -> userId.isPresent() && passkey.getUserId().equals(userId.get()))
                .map(JpaCredentialRepository::registered);
    }

    @Override
    public Set<RegisteredCredential> lookupAll(ByteArray credentialId) {
        return passkeys.findByCredentialId(credentialId.getBytes())
                .map(passkey -> Set.of(registered(passkey)))
                .orElse(Set.of());
    }

    private Optional<User> userByUsername(String username) {
        return username == null ? Optional.empty() : users.findByEmailIgnoreCase(EmailAddress.normalize(username));
    }

    static RegisteredCredential registered(Passkey passkey) {
        return RegisteredCredential.builder()
                .credentialId(new ByteArray(passkey.getCredentialId()))
                .userHandle(UserHandles.of(passkey.getUserId()))
                .publicKeyCose(new ByteArray(passkey.getPublicKey()))
                .signatureCount(passkey.getSignCount())
                .transports(transports(passkey))
                .backupEligible(passkey.isBackupEligible())
                .backupState(passkey.isBackupState())
                .build();
    }

    static PublicKeyCredentialDescriptor descriptor(Passkey passkey) {
        return PublicKeyCredentialDescriptor.builder()
                .id(new ByteArray(passkey.getCredentialId()))
                .transports(transports(passkey))
                .build();
    }

    private static Set<AuthenticatorTransport> transports(Passkey passkey) {
        return passkey.getTransports().stream().map(AuthenticatorTransport::of)
                .collect(Collectors.toUnmodifiableSet());
    }
}
