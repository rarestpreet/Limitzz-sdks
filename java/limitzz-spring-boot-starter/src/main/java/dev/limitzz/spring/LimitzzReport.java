package dev.limitzz.spring;

import dev.limitzz.client.Decision;
import dev.limitzz.client.FeedbackOutcome;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Per-request access to the Limitzz decision, and login outcome reporting:
 *
 * <pre>{@code
 * @PostMapping("/login")
 * ResponseEntity<?> login(@RequestBody Credentials c, HttpServletRequest request) {
 *     boolean ok = auth.verify(c);
 *     LimitzzReport.outcome(request, ok ? FeedbackOutcome.LOGIN_SUCCESS
 *             : exists ? FeedbackOutcome.LOGIN_FAILED_BAD_PASSWORD : FeedbackOutcome.LOGIN_FAILED_UNKNOWN_USER);
 *     ...
 * }
 * }</pre>
 *
 * Without an explicit outcome, a 401 or 403 answer on a login route already counts as a failure.
 */
public final class LimitzzReport {

    static final String DECISION_ATTRIBUTE = LimitzzReport.class.getName() + ".decision";
    static final String OUTCOME_ATTRIBUTE = LimitzzReport.class.getName() + ".outcome";

    private LimitzzReport() {
    }

    /** Records the outcome; it is sent with the status code when the request completes (one report per decision). */
    public static void outcome(HttpServletRequest request, FeedbackOutcome outcome) {
        request.setAttribute(OUTCOME_ATTRIBUTE, outcome);
    }

    /** The decision for this request, or null when Limitzz did not run (excluded path, configuration error). */
    public static Decision decision(HttpServletRequest request) {
        Object d = request.getAttribute(DECISION_ATTRIBUTE);
        return d instanceof Decision decision ? decision : null;
    }
}
