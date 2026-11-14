package lk.agentpass.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Passkey (WebAuthn) settings under {@code agentpass.webauthn} (FR-07). Checked at startup: a wrong relying party
 * id or origin makes every passkey ceremony fail with an error the browser does not explain.
 *
 * @param rpId               the relying party id: the site's domain, {@code localhost} in development. Passkeys only
 *                           work for this domain and its subdomains, which is what makes them phishing-proof.
 * @param rpName             the name the device shows ("AgentPass")
 * @param origins            the exact origins (scheme, host, port) pages may run on; each must belong to the rp id
 * @param reauthWindow       adding a passkey needs a login at most this old
 * @param maxPasskeysPerUser how many passkeys one account may have
 * @param ceremonyTimeout    how long a started registration or login stays valid
 */
public record WebAuthnSettings(
        @NotBlank String rpId,
        @NotBlank String rpName,
        @NotEmpty List<String> origins,
        @NotNull Duration reauthWindow,
        @Min(1) int maxPasskeysPerUser,
        @NotNull Duration ceremonyTimeout) {

    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");

    public WebAuthnSettings {
        origins = List.copyOf(origins);
        requireValid(rpId, origins);
    }

    /**
     * @throws IllegalArgumentException naming the broken rule
     */
    static void requireValid(String rpId, List<String> origins) {
        if (rpId == null || rpId.isBlank() || IPV4.matcher(rpId).matches() || rpId.contains(":")
                || rpId.contains("/")) {
            throw new IllegalArgumentException("agentpass.webauthn.rp-id '" + rpId
                    + "' is invalid: it must be a domain name such as localhost or example.com, never an IP address");
        }
        for (String origin : origins) {
            URI uri;
            try {
                uri = new URI(origin);
            } catch (URISyntaxException e) {
                throw invalidOrigin(origin, "it is not a valid URL");
            }
            String host = uri.getHost();
            if (host == null || uri.getRawPath() != null && !uri.getRawPath().isEmpty()
                    || uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getRawUserInfo() != null) {
                throw invalidOrigin(origin, "an origin is only scheme://host[:port], with no path");
            }
            boolean localHttp = "http".equals(uri.getScheme()) && "localhost".equals(host);
            if (!"https".equals(uri.getScheme()) && !localHttp) {
                throw invalidOrigin(origin, "it must use https (plain http only for localhost)");
            }
            if (!host.equals(rpId) && !host.endsWith("." + rpId)) {
                throw invalidOrigin(origin, "its host must be the rp-id '" + rpId + "' or a subdomain of it");
            }
        }
    }

    private static IllegalArgumentException invalidOrigin(String origin, String rule) {
        return new IllegalArgumentException("agentpass.webauthn.origins entry '" + origin + "' is invalid: " + rule);
    }
}
