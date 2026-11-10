package lk.agentpass.keys;

import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * AgentPass's own public keys for checking token signatures, read from {@link KeyService} (never over HTTP).
 *
 * <p>Kept in memory. An unknown {@code kid} triggers a reload, at most once per {@link #MIN_REFRESH_INTERVAL}, so a
 * stream of tokens with made-up kids cannot turn into a stream of database queries.
 */
@Component
public class PublicKeySource implements JWKSource<SecurityContext> {

    static final Duration MIN_REFRESH_INTERVAL = Duration.ofSeconds(5);

    private final KeyService keyService;
    private final Clock clock;
    private volatile JWKSet keys;
    private volatile Instant loadedAt = Instant.MIN;

    public PublicKeySource(KeyService keyService, Clock clock) {
        this.keyService = keyService;
        this.clock = clock;
    }

    @Override
    public List<JWK> get(JWKSelector selector, SecurityContext context) {
        JWKSet current = keys;
        List<JWK> found = selector.select(current != null ? current : load(true));
        if (found.isEmpty()) {
            found = selector.select(load(false));
        }
        return found;
    }

    /**
     * @param onlyIfMissing load only when nothing is loaded yet; otherwise reload unless the last load was recent
     */
    private synchronized JWKSet load(boolean onlyIfMissing) {
        Instant now = clock.instant();
        if (keys != null && (onlyIfMissing || now.isBefore(loadedAt.plus(MIN_REFRESH_INTERVAL)))) {
            return keys;
        }
        keys = keyService.publicJwks();
        loadedAt = now;
        return keys;
    }
}
