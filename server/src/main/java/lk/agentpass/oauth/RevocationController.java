package lk.agentpass.oauth;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Optional;
import lk.agentpass.oauth.ClientAuthentication.Authenticated;
import lk.agentpass.oauth.ClientAuthentication.Failed;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /revoke} (RFC 7009): "I am done with this token, cancel it", for example at logout.
 *
 * <p>The client must identify itself as at {@code /token}. The answer is 200 with no body whatever the token was,
 * so nobody can use this endpoint to find out which tokens exist.
 */
@RestController
public class RevocationController {

    private final ClientAuthenticator clientAuthenticator;
    private final RevocationService revocation;

    public RevocationController(ClientAuthenticator clientAuthenticator, RevocationService revocation) {
        this.clientAuthenticator = clientAuthenticator;
        this.revocation = revocation;
    }

    @PostMapping(path = "/revoke", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    ResponseEntity<?> revoke(@RequestBody(required = false) MultiValueMap<String, String> body,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            HttpServletRequest request) {
        MultiValueMap<String, String> form = OAuthResponses.formOrEmpty(body);
        Optional<ResponseEntity<?>> malformed = OAuthResponses.malformed(request, form);
        if (malformed.isPresent()) {
            return malformed.get();
        }
        Client client;
        switch (clientAuthenticator.authenticate(authorization, form)) {
            case Failed failed -> {
                return OAuthResponses.clientError(failed);
            }
            case Authenticated authenticated -> client = authenticated.client();
        }
        String token = form.getFirst("token");
        if (token == null || token.isEmpty()) {
            return OAuthResponses.error(HttpStatus.BAD_REQUEST, "invalid_request", "token is required");
        }
        revocation.revoke(token, client, form.getFirst("token_type_hint"));
        return OAuthResponses.okEmpty();
    }
}
