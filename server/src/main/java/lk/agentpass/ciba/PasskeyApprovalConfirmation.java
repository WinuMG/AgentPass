package lk.agentpass.ciba;

import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.web.OneTimeClaims;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * The real check: the user confirmed with their own passkey ({@code /api/auth/passkey/confirm/*}) no longer ago than
 * {@code agentpass.ciba-confirm-window}. The confirmation is removed either way: one confirmation, one approval.
 *
 * <p>"One approval" holds across requests and server copies: two approvals sent at the same moment with the same
 * confirmation both read it from their own copy of the session, so the confirmation is also claimed once in Redis
 * ({@link OneTimeClaims}), and only the request that wins the claim may approve.
 */
@Component
@Profile("!" + SkippedApprovalConfirmation.PROFILE)
class PasskeyApprovalConfirmation implements ApprovalConfirmation {

    private final Clock clock;
    private final Duration confirmWindow;
    private final OneTimeClaims claims;

    PasskeyApprovalConfirmation(Clock clock,
            @Value("${agentpass.ciba-confirm-window:5m}") Duration confirmWindow, OneTimeClaims claims) {
        this.clock = clock;
        this.confirmWindow = confirmWindow;
        this.claims = claims;
    }

    @Override
    public boolean use(HttpSession session) {
        if (session == null) {
            return false;
        }
        Object confirmedAt = session.getAttribute(SessionKeys.PASSKEY_CONFIRMED_AT);
        session.removeAttribute(SessionKeys.PASSKEY_CONFIRMED_AT);
        if (!(confirmedAt instanceof Instant at) || at.isBefore(clock.instant().minus(confirmWindow))) {
            return false;
        }
        // The same session and the same confirmation time name the same confirmation in every concurrent request.
        return claims.claim("passkey-confirmation:" + session.getId() + ":" + at, confirmWindow);
    }

    @Override
    public String method() {
        return "passkey";
    }
}
