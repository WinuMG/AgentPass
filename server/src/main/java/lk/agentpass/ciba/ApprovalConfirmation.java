package lk.agentpass.ciba;

import jakarta.servlet.http.HttpSession;

/**
 * How {@link ApprovalsController} makes sure it really is the user who approves a risky action.
 *
 * <p>Normally that is {@link PasskeyApprovalConfirmation}: a fresh passkey confirmation, used up by the approval.
 * Only the {@code e2e} profile swaps in {@link SkippedApprovalConfirmation}, so an automated test can approve without
 * a phone.
 */
public interface ApprovalConfirmation {

    /** Takes this session's confirmation; {@code true} when there was a valid one. */
    boolean use(HttpSession session);

    /** How the approval was confirmed, for the {@code ciba.approved} audit event. */
    String method();
}
