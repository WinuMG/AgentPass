package lk.agentpass.keys;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Reads and writes {@link SigningKey} rows.
 */
public interface SigningKeyRepository extends JpaRepository<SigningKey, String> {

    Optional<SigningKey> findByStatus(String status);

    List<SigningKey> findByStatusInOrderByCreatedAtDesc(Collection<String> statuses);
}
