package lk.agentpass.authn.passkey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yubico.webauthn.data.ByteArray;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lk.agentpass.authn.UserRepository;
import org.junit.jupiter.api.Test;

/**
 * The user handle conversion and the Yubico credential repository, without a database.
 */
class PasskeyUnitTest {

    @Test
    void aUserHandleIsTheUuidAsSixteenBytes() {
        UUID userId = UUID.randomUUID();

        ByteArray handle = UserHandles.of(userId);

        assertThat(handle.size()).isEqualTo(16);
        assertThat(UserHandles.userId(handle)).contains(userId);
    }

    @Test
    void bytesOfAnotherLengthAreNoUserHandle() {
        assertThat(UserHandles.userId(new ByteArray(new byte[15]))).isEmpty();
        assertThat(UserHandles.userId(new ByteArray(new byte[17]))).isEmpty();
        assertThat(UserHandles.userId(null)).isEmpty();
    }

    @Test
    void lookupNeedsTheRightUserForTheCredential() {
        UUID owner = UUID.randomUUID();
        byte[] credentialId = {1, 2, 3, 4};
        Passkey passkey = new Passkey(owner, credentialId, new byte[] {9}, 7, List.of("internal", "usb"), "Key",
                null, true, false, true, Instant.now());
        PasskeyRepository passkeys = mock(PasskeyRepository.class);
        when(passkeys.findByCredentialId(credentialId)).thenReturn(Optional.of(passkey));
        JpaCredentialRepository repository = new JpaCredentialRepository(passkeys, mock(UserRepository.class));

        assertThat(repository.lookup(new ByteArray(credentialId), UserHandles.of(owner))).hasValueSatisfying(
                credential -> {
                    assertThat(credential.getSignatureCount()).isEqualTo(7);
                    assertThat(credential.getUserHandle()).isEqualTo(UserHandles.of(owner));
                });
        assertThat(repository.lookup(new ByteArray(credentialId), UserHandles.of(UUID.randomUUID()))).isEmpty();
        assertThat(repository.lookup(new ByteArray(credentialId), new ByteArray(new byte[3]))).isEmpty();
        assertThat(repository.lookupAll(new ByteArray(credentialId))).hasSize(1);
    }

    @Test
    void descriptorsCarryTheTransports() {
        Passkey passkey = new Passkey(UUID.randomUUID(), new byte[] {1}, new byte[] {9}, 0, List.of("hybrid", "usb"),
                "Key", null, false, false, true, Instant.now());

        assertThat(JpaCredentialRepository.descriptor(passkey).getTransports()).hasValueSatisfying(transports ->
                assertThat(transports).extracting(t -> t.getId()).containsExactlyInAnyOrder("hybrid", "usb"));
    }

    @Test
    void aPasskeyPrintsWithoutItsKeys() {
        Passkey passkey = new Passkey(UUID.randomUUID(), new byte[] {1}, new byte[] {9}, 0, List.of(), "Key", null,
                false, false, true, Instant.now());

        assertThat(passkey.toString()).startsWith("Passkey[id=").doesNotContain("[1]").doesNotContain("[9]");
    }
}
