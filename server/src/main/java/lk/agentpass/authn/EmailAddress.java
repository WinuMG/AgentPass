package lk.agentpass.authn;

import java.util.Locale;

/**
 * The single place where email addresses are normalised, so sign-up and login always agree on what
 * "the same email" means.
 */
public final class EmailAddress {

    private EmailAddress() {
    }

    /**
     * Trims surrounding spaces and lower-cases the address ({@code " Kasun@Example.COM "} becomes
     * {@code "kasun@example.com"}). {@code null} becomes an empty string.
     */
    public static String normalize(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }
}
