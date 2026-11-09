package lk.agentpass.oauth;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Reads and writes {@link Client} rows.
 */
public interface ClientRepository extends JpaRepository<Client, String> {
}
