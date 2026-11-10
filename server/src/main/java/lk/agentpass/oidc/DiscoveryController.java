package lk.agentpass.oidc;

import java.time.Duration;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The server's "menu" at two addresses with the same content from {@link ServerMetadata}:
 * {@code /.well-known/openid-configuration} (OIDC Discovery) and {@code /.well-known/oauth-authorization-server}
 * (RFC 8414, read by MCP clients).
 */
@RestController
public class DiscoveryController {

    private static final CacheControl CACHE = CacheControl.maxAge(Duration.ofMinutes(5)).cachePublic();

    private final ServerMetadata metadata;

    public DiscoveryController(ServerMetadata metadata) {
        this.metadata = metadata;
    }

    @GetMapping({"/.well-known/openid-configuration", "/.well-known/oauth-authorization-server"})
    ResponseEntity<Map<String, Object>> metadata() {
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CACHE)
                .body(metadata.document());
    }
}
