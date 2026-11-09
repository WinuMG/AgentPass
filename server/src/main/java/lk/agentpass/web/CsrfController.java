package lk.agentpass.web;

import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Gives the React app its CSRF cookie. Spring Security creates the {@code XSRF-TOKEN} cookie lazily, only when
 * the token is first used; the app calls this once before its first POST.
 */
@RestController
public class CsrfController {

    @GetMapping("/api/auth/csrf")
    ResponseEntity<Void> csrf(CsrfToken token) {
        // Reading the token is what makes Spring Security write the cookie.
        token.getToken();
        return ResponseEntity.noContent().build();
    }
}
