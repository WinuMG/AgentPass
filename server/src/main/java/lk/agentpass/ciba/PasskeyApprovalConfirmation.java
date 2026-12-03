package lk.agentpass.ciba;

import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import lk.agentpass.authn.SessionKeys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.util.WebUtils;

/**
 * The real check: the user confirmed with their own passkey ({@code /api/auth/passkey/confirm/*}) no longer ago than
 * {@code agentpass.ciba-confirm-window}. The confirmation is removed either way: one confirmation, one approval.
 */
@Component
@Profile("!" + SkippedApprovalConfirmation.PROFILE)
class PasskeyApprovalConfirmation implements ApprovalConfirmation {

    private final Clock clock;
    private final Duration confirmWindow;

    PasskeyApprovalConfirmation(Clock clock,
            @Value("${agentpass.ciba-confirm-window:5m}") Duration confirmWindow) {
        this.clock = clock;
        this.confirmWindow = confirmWindow;
    }

    @Override
    public boolean use(HttpSession session) {
        if (session == null) {
            return false;
        }
        synchronized (WebUtils.getSessionMutex(session)) {
            Object confirmedAt = session.getAttribute(SessionKeys.PASSKEY_CONFIRMED_AT);
            session.removeAttribute(SessionKeys.PASSKEY_CONFIRMED_AT);
            return confirmedAt instanceof Instant at && !at.isBefore(clock.instant().minus(confirmWindow));
        }
    }

    @Override
    public String method() {
        return "passkey";
    }
}
