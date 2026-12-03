package lk.agentpass.keys;

import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /jwks.json}: the public keys that check AgentPass token signatures (RFC 7517).
 *
 * <p>Lists the next, active and retired keys. Cached for 5 minutes only, so a key added for rotation is seen quickly;
 * a next key is never promoted sooner than that ({@link KeyRotationSettings#minPublishTime()}).
 */
@RestController
public class JwksController {

    private final KeyService keyService;

    public JwksController(KeyService keyService) {
        this.keyService = keyService;
    }

    @GetMapping("/jwks.json")
    ResponseEntity<Map<String, Object>> jwks() {
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.maxAge(KeyRotationSettings.JWKS_CACHE_TIME).cachePublic())
                // true: public keys only, even if a private key ever got into the set
                .body(keyService.publicJwks().toJSONObject(true));
    }
}
