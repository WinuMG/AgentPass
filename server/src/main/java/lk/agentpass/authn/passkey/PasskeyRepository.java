package lk.agentpass.authn.passkey;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Reads and writes {@link Passkey} rows.
 */
public interface PasskeyRepository extends JpaRepository<Passkey, UUID> {

    Optional<Passkey> findByCredentialId(byte[] credentialId);

    List<Passkey> findByUserIdOrderByCreatedAt(UUID userId);

    long countByUserId(UUID userId);

    Optional<Passkey> findByIdAndUserId(UUID id, UUID userId);
}
