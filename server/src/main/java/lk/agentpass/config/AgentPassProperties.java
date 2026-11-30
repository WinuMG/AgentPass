package lk.agentpass.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Typed settings under the {@code agentpass.*} prefix in {@code application.yml}.
 *
 * @param issuer            the {@code iss} claim and base URL published in discovery
 * @param accessTokenTtl    lifetime of access tokens (5 to 15 minutes)
 * @param idTokenTtl        lifetime of ID tokens
 * @param refreshTokenTtl   lifetime of a refresh token family
 * @param authorizationCodeTtl lifetime of a one-time authorization code (60 seconds)
 * @param cibaRequestTtl    how long a CIBA approval request stays open (2 minutes)
 * @param loginRateLimit    how many failed logins are allowed before login is blocked
 * @param masterKey         encrypts private keys and other secrets at rest ({@code AGENTPASS_MASTER_KEY})
 * @param introspectionClients ids of the trusted APIs: they may call {@code /introspect} and {@code /audit/events}
 * @param webauthn          passkey settings
 */
@Validated
@ConfigurationProperties(prefix = "agentpass")
public record AgentPassProperties(
        @NotBlank String issuer,
        @NotNull Duration accessTokenTtl,
        @NotNull Duration idTokenTtl,
        @NotNull Duration refreshTokenTtl,
        @NotNull Duration authorizationCodeTtl,
        @NotNull Duration cibaRequestTtl,
        @NotNull @Valid LoginRateLimit loginRateLimit,
        @NotNull MasterKey masterKey,
        @DefaultValue List<String> introspectionClients,
        @NotNull @Valid WebAuthnSettings webauthn) {

    public AgentPassProperties {
        IssuerUrl.requireValid(issuer);
    }

    /**
     * Failed-login limits (security checklist: "too many login attempts → rate limited").
     *
     * @param maxFailuresPerEmail failures for one email before that email is blocked
     * @param maxFailuresPerIp    failures from one IP address before that address is blocked
     * @param window              how long failures are counted, and how long a block lasts
     */
    public record LoginRateLimit(
            @Min(1) int maxFailuresPerEmail,
            @Min(1) int maxFailuresPerIp,
            @NotNull Duration window) {
    }
}
