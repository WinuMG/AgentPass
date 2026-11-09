package lk.agentpass.oauth;

/**
 * Outcome of checking a {@code /authorize} request.
 */
public sealed interface AuthorizeValidation {

    /** Every check passed. */
    record Valid(AuthorizationRequest request) implements AuthorizeValidation {
    }

    /**
     * The app or its return address cannot be trusted: show our own error page and never redirect anywhere the
     * request names.
     */
    record ShowError(Reason reason) implements AuthorizeValidation {
    }

    /** The app and return address are trusted, so the error goes back to the app (RFC 6749, Section 4.1.2.1). */
    record RedirectError(String redirectUri, String error, String description, String state)
            implements AuthorizeValidation {
    }

    /** Why the error page is shown. The name goes into the error page URL, so it must stay stable. */
    enum Reason {
        UNKNOWN_CLIENT,
        INVALID_REDIRECT_URI
    }
}
