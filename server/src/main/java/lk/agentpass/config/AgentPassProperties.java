package lk.agentpass.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Typed settings under the {@code agentpass.*} prefix in {@code application.yml}.
 *
 * @param issuer            the {@code iss} claim and base URL published in discovery
 * @param accessTokenTtl    lifetime of access tokens (5 to 15 minutes)
 * @param refreshTokenTtl   lifetime of a refresh token family
 * @param authorizationCodeTtl lifetime of a one-time authorization code (60 seconds)
 * @param cibaRequestTtl    how long a CIBA approval request stays open (2 minutes)
 */
@Validated
@ConfigurationProperties(prefix = "agentpass")
public record AgentPassProperties(
        @NotBlank String issuer,
        @NotNull Duration accessTokenTtl,
        @NotNull Duration refreshTokenTtl,
        @NotNull Duration authorizationCodeTtl,
        @NotNull Duration cibaRequestTtl) {
}
