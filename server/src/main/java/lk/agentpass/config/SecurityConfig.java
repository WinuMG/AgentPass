package lk.agentpass.config;

import lk.agentpass.web.SpaPages;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;

/**
 * Spring Security is used only for plumbing: CSRF protection, security headers and password hashing.
 * Every OAuth / OIDC endpoint is implemented by AgentPass itself.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, CsrfTokenRepository csrfTokenRepository)
            throws Exception {
        http
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/.well-known/**",
                                "/jwks.json",
                                "/actuator/health/**",
                                "/actuator/info",
                                "/error")
                        .permitAll()
                        // The React pages (index.html for every page route) and their built files.
                        .requestMatchers(SpaPages.ROUTES.toArray(String[]::new)).permitAll()
                        .requestMatchers("/index.html", "/assets/**", "/favicon.svg").permitAll()
                        // JSON API behind the pages; the controllers check the AgentPass session themselves.
                        .requestMatchers("/api/auth/**", "/api/account", "/api/consent").permitAll()
                        // OAuth endpoints check the request, the session or the client themselves.
                        .requestMatchers("/authorize", "/token").permitAll()
                        // Locked down until each feature adds its own rules.
                        .anyRequest().denyAll())
                // Single-page app CSRF: the token is in the XSRF-TOKEN cookie, and the React app sends it back in
                // the X-XSRF-TOKEN header on every POST. A page on another site can neither read the cookie nor
                // set the header.
                // /token is called by app servers with client credentials, not by a browser with our cookies, so
                // CSRF does not apply there (and only there).
                .csrf(csrf -> csrf.spa().csrfTokenRepository(csrfTokenRepository).ignoringRequestMatchers("/token"))
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp.policyDirectives(
                                "default-src 'self'; frame-ancestors 'none'; form-action 'self'"))
                        .referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.NO_REFERRER)))
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                // authn.LoginController owns logout (POST /api/auth/logout).
                .logout(logout -> logout.disable());
        return http.build();
    }

    /**
     * The CSRF cookie store, as a bean so login and logout can issue a fresh token (an old token must not survive
     * a change of who is logged in).
     */
    @Bean
    CsrfTokenRepository csrfTokenRepository() {
        CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repository.setCookieCustomizer(cookie -> cookie.sameSite("Lax").path("/"));
        return repository;
    }

    /** Argon2id with Spring Security's recommended parameters (FR-01). */
    @Bean
    PasswordEncoder passwordEncoder() {
        return Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    }
}
