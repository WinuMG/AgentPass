package lk.agentpass.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;

/**
 * Spring Security is used only for plumbing: CSRF protection, security headers and password hashing.
 * Every OAuth / OIDC endpoint is implemented by AgentPass itself.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/.well-known/**",
                                "/jwks.json",
                                "/actuator/health/**",
                                "/actuator/info",
                                "/error",
                                "/css/**",
                                // Pages of the authn package; they check the AgentPass session themselves.
                                "/signup",
                                "/login",
                                "/logout",
                                "/account")
                        .permitAll()
                        // Locked down until each feature adds its own rules.
                        .anyRequest().denyAll())
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp.policyDirectives(
                                "default-src 'self'; frame-ancestors 'none'; form-action 'self'"))
                        .referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.NO_REFERRER)))
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                // authn.LoginController owns POST /logout; Spring's filter would otherwise answer it first.
                .logout(logout -> logout.disable());
        return http.build();
    }

    /** Argon2id with Spring Security's recommended parameters (FR-01). */
    @Bean
    PasswordEncoder passwordEncoder() {
        return Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    }
}
