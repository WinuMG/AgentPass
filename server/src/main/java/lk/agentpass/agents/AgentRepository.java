package lk.agentpass.agents;

import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface AgentRepository extends JpaRepository<Agent, UUID> {

    Optional<Agent> findByClientId(String clientId);

    /** The agent, locked until the transaction ends: two changes of one agent take turns. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Agent a where a.id = :id")
    Optional<Agent> findByIdForUpdate(UUID id);

    boolean existsByClientId(String clientId);

    List<Agent> findByOwnerUserId(UUID ownerUserId, Sort sort);

    /** Which of these client ids belong to agents (for the Apps list). */
    @Query("select a.clientId from Agent a where a.clientId in :clientIds")
    List<String> findAgentClientIds(Collection<String> clientIds);
}
