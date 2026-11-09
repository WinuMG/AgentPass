package lk.agentpass.oauth;

import java.io.Serial;
import java.io.Serializable;

/**
 * A checked {@code /authorize} request waiting in the session for the user's Allow or Deny.
 *
 * @param id      random id the consent page sends back, so the answer is for the request the user actually saw
 *                (a second {@code /authorize} in another tab replaces the pending request)
 * @param request the request being answered
 */
record PendingAuthorization(String id, AuthorizationRequest request) implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;
}
