package lk.agentpass.oauth;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * "Does the app this token was issued to still exist, and is it the same app?" An admin may delete an app (and its
 * refresh tokens go with it), and may later register a new app under the same id. The deleted app's access tokens
 * must stop at once, and must never come back to life for the new app: a token counts only if its app exists and was
 * created no later than the token was issued.
 *
 * <p>Token times are whole seconds, so a new app made within the same second as an old token of a deleted app with
 * the same id would accept it; an admin cannot delete and re-register an app that fast in practice.
 */
@Component
public class ExistingClients {

    private final ClientRepository clients;

    public ExistingClients(ClientRepository clients) {
        this.clients = clients;
    }

    /**
     * @param issuedAt the token's {@code iat} (whole seconds, so the app's creation time is cut to seconds too)
     */
    @Transactional(readOnly = true)
    public boolean existedWhenIssued(String clientId, Instant issuedAt) {
        return clients.findById(clientId)
                .map(client -> !client.getCreatedAt().truncatedTo(ChronoUnit.SECONDS).isAfter(issuedAt))
                .orElse(false);
    }
}
