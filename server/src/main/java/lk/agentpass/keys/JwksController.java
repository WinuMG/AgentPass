package lk.agentpass.keys;

import java.time.Duration;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /jwks.json}: the public keys that check AgentPass token signatures (RFC 7517).
 *
 * <p>Cached for 5 minutes only, so a key added for rotation is seen quickly.
 */
@RestController
public class JwksController {

    private static final Duration MAX_AGE = Duration.ofMinutes(5);

    private final KeyService keyService;

    public JwksController(KeyService keyService) {
        this.keyService = keyService;
    }

    @GetMapping("/jwks.json")
    ResponseEntity<Map<String, Object>> jwks() {
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.maxAge(MAX_AGE).cachePublic())
                // true: public keys only, even if a private key ever got into the set
                .body(keyService.publicJwks().toJSONObject(true));
    }
}
