package lk.agentpass.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Where the admin console runs ({@code agentpass.console.url}, env {@code AGENTPASS_CONSOLE_URL}). An admin whose
 * login started from the console is sent back there afterwards, and the Account page links to it for admins.
 *
 * <p>Only this setting decides the address, never the login request: the request can only say "console", so the
 * login can never be used to send someone to a site of an attacker's choosing (no open redirect). Same rules as the
 * issuer: https, or plain http on localhost only.
 *
 * @param url the console's address, e.g. {@code https://console.agentpass.example}
 */
@ConfigurationProperties(prefix = "agentpass.console")
public record ConsoleSettings(@DefaultValue("http://localhost:5174") String url) {

    public ConsoleSettings {
        try {
            IssuerUrl.requireValid(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(e.getMessage().replace("agentpass.issuer", "agentpass.console.url"), e);
        }
    }
}
