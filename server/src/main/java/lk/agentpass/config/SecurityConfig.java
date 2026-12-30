package lk.agentpass.config;

import jakarta.servlet.DispatcherType;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import lk.agentpass.web.PageCsrfTokenRepository;
import lk.agentpass.web.SpaPages;
import org.springframework.boot.actuate.autoconfigure.web.server.ManagementPortType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.header.writers.CrossOriginOpenerPolicyHeaderWriter;
import org.springframework.security.web.header.writers.CrossOriginResourcePolicyHeaderWriter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * Spring Security is used only for plumbing: CSRF protection, security headers and password hashing.
 * Every OAuth / OIDC endpoint is implemented by AgentPass itself.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    /**
     * Endpoints for apps and APIs, not for our pages: they authenticate with client credentials or a bearer token,
     * never with our cookies, so they need no CSRF token and never get the {@code XSRF-TOKEN} cookie.
     */
    static final Set<String> TOKEN_APIS = Set.of("/token", "/userinfo", "/revoke", "/introspect", "/bc-authorize",
            "/register", "/audit/events", "/internal/api/tool-authorizations", "/jwks.json");

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, CsrfTokenRepository csrfTokenRepository,
            Environment environment) throws Exception {
        // Metrics are served only on the separate management port (MANAGEMENT_PORT, default 9091), which is never
        // published to the internet; there Prometheus reads them without logging in. When actuator shares the public
        // port (tests), /actuator/prometheus stays locked.
        boolean metricsOnOwnPort = ManagementPortType.get(environment) == ManagementPortType.DIFFERENT;
        http
                .authorizeHttpRequests(auth -> {
                    if (metricsOnOwnPort) {
                        auth.requestMatchers("/actuator/prometheus").permitAll();
                    }
                    auth
                        // The server's own answer after an error. Nobody can ask for /error directly: that would count
                        // as a server error and set off the alarm.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(
                                "/.well-known/**",
                                "/jwks.json",
                                "/actuator/health/**",
                                "/actuator/info")
                        .permitAll()
                        // The React pages (index.html for every page route) and their built files.
                        .requestMatchers(SpaPages.ROUTES.toArray(String[]::new)).permitAll()
                        .requestMatchers("/", "/index.html", "/assets/**", "/favicon.svg").permitAll()
                        // JSON API behind the pages; the controllers check the AgentPass session themselves.
                        .requestMatchers("/api/auth/**", "/api/account", "/api/account/**", "/api/consent",
                                "/api/approvals", "/api/approvals/**").permitAll()
                        // Admin API: admin.AdminGuard checks the session, the admin flag and a strong login.
                        .requestMatchers("/admin/api/**").permitAll()
                        // OAuth endpoints check the request, the session, the client or the bearer token themselves.
                        .requestMatchers("/authorize", "/token", "/userinfo", "/revoke", "/introspect", "/bc-authorize",
                                "/register")
                        .permitAll()
                        // Trusted APIs report tool calls; oauth.AuditEventsController checks their credentials.
                        .requestMatchers(HttpMethod.POST, "/audit/events").permitAll()
                        // They also ask before every tool: admission.ToolAuthorizationController checks the same.
                        .requestMatchers(HttpMethod.POST, "/internal/api/tool-authorizations").permitAll()
                        // Locked down until each feature adds its own rules.
                        .anyRequest().denyAll();
                })
                // Single-page app CSRF: the token is in the XSRF-TOKEN cookie, and the React app sends it back in
                // the X-XSRF-TOKEN header on every POST. A page on another site can neither read the cookie nor
                // set the header.
                // The OAuth endpoints below use client credentials or a bearer token, never our cookies, so CSRF
                // does not apply there, and only there. /authorize is the exception that uses the session: an app on
                // another site posting to it (OIDC Core 3.1.2.1) can do exactly what a link with the same
                // parameters does, and nothing more.
                .csrf(csrf -> csrf.spa().csrfTokenRepository(csrfTokenRepository)
                        .ignoringRequestMatchers("/authorize")
                        .ignoringRequestMatchers(TOKEN_APIS.toArray(String[]::new)))
                .cors(cors -> cors.configurationSource(publicEndpointsCors()))
                // Day 56 (OWASP ZAP baseline): base-uri and object-src do not fall back to default-src, so they are
                // set on their own; the page gets no camera, microphone, location or payment access, keeps passkeys,
                // and does not share its window with pages it opens or that open it.
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp.policyDirectives(
                                "default-src 'self'; frame-ancestors 'none'; form-action 'self'; base-uri 'self'; "
                                        + "object-src 'none'"))
                        .referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.NO_REFERRER))
                        .permissionsPolicyHeader(permissions -> permissions.policy(
                                "camera=(), microphone=(), geolocation=(), payment=(), "
                                        + "publickey-credentials-get=(self), publickey-credentials-create=(self)"))
                        .crossOriginOpenerPolicy(opener -> opener.policy(
                                CrossOriginOpenerPolicyHeaderWriter.CrossOriginOpenerPolicy.SAME_ORIGIN))
                        // Other sites cannot embed our files. Apps that fetch the JWKS with CORS are not affected.
                        .crossOriginResourcePolicy(resource -> resource.policy(
                                CrossOriginResourcePolicyHeaderWriter.CrossOriginResourcePolicy.SAME_ORIGIN)))
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                // authn.LoginController owns logout (POST /api/auth/logout).
                .logout(logout -> logout.disable());
        return http.build();
    }

    /**
     * Browser apps on other sites may read the public metadata and call {@code /userinfo} with a bearer token.
     * Credentials (cookies) are never allowed cross-origin, so this cannot be used to act as a logged-in user.
     * Every other path, including the page API, gets no CORS headers at all.
     */
    static CorsConfigurationSource publicEndpointsCors() {
        CorsConfiguration metadata = new CorsConfiguration();
        metadata.addAllowedOrigin("*");
        metadata.setAllowCredentials(false);
        metadata.setAllowedMethods(List.of("GET", "HEAD", "OPTIONS"));
        metadata.setMaxAge(Duration.ofHours(1));

        CorsConfiguration userInfo = new CorsConfiguration();
        userInfo.addAllowedOrigin("*");
        userInfo.setAllowCredentials(false);
        userInfo.setAllowedMethods(List.of("GET", "POST", "OPTIONS"));
        userInfo.setAllowedHeaders(List.of(HttpHeaders.AUTHORIZATION, HttpHeaders.CONTENT_TYPE));
        userInfo.setExposedHeaders(List.of(HttpHeaders.WWW_AUTHENTICATE));
        userInfo.setMaxAge(Duration.ofHours(1));

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/.well-known/**", metadata);
        source.registerCorsConfiguration("/jwks.json", metadata);
        source.registerCorsConfiguration("/userinfo", userInfo);
        return source;
    }

    /**
     * The CSRF cookie store, as a bean so login and logout can issue a fresh token (an old token must not survive
     * a change of who is logged in).
     */
    @Bean
    CsrfTokenRepository csrfTokenRepository() {
        CookieCsrfTokenRepository cookies = CookieCsrfTokenRepository.withHttpOnlyFalse();
        cookies.setCookieCustomizer(cookie -> cookie.sameSite("Lax").path("/"));
        return new PageCsrfTokenRepository(cookies, TOKEN_APIS);
    }

    /** Argon2id with Spring Security's recommended parameters (FR-01). */
    @Bean
    PasswordEncoder passwordEncoder() {
        return Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    }
}
