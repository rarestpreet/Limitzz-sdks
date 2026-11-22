package dev.limitzz.client;

import java.util.List;

/**
 * Base of every exception the client throws. Subclasses: {@link Authentication}, {@link Scope},
 * {@link CallerNotAllowed}, {@link QuotaExceeded}, {@link LimitReached}, {@link NotFound}, {@link Conflict},
 * {@link Validation}, {@link Throttled}, {@link Network}.
 */
public class LimitzzException extends RuntimeException {

    private final int status;
    private final List<String> reasons;
    private final String decisionId;
    private final List<List<String>> fieldErrors;
    private final Long retryAfterSeconds;

    public LimitzzException(String message, int status, List<String> reasons, String decisionId,
                            List<List<String>> fieldErrors, Long retryAfterSeconds, Throwable cause) {
        super(message, cause);
        this.status = status;
        this.reasons = reasons != null ? List.copyOf(reasons) : List.of();
        this.decisionId = decisionId;
        this.fieldErrors = fieldErrors != null ? fieldErrors : List.of();
        this.retryAfterSeconds = retryAfterSeconds;
    }

    /** HTTP status, or 0 when Limitzz could not be reached. */
    public int status() { return status; }
    public List<String> reasons() { return reasons; }
    public String decisionId() { return decisionId; }
    /** [field, message] pairs for validation errors. */
    public List<List<String>> fieldErrors() { return fieldErrors; }
    public Long retryAfterSeconds() { return retryAfterSeconds; }

    /** 401: missing, unknown, expired or inactive API key. */
    public static class Authentication extends LimitzzException {
        public Authentication(String m, int s, List<String> r, String d, List<List<String>> f, Long ra) { super(m, s, r, d, f, ra, null); }
    }
    /** 403: the key lacks the Manage permission (API_KEY_SCOPE). */
    public static class Scope extends LimitzzException {
        public Scope(String m, int s, List<String> r, String d, List<List<String>> f, Long ra) { super(m, s, r, d, f, ra, null); }
    }
    /** 403: the calling server is not in the key's allowed server IPs. */
    public static class CallerNotAllowed extends LimitzzException {
        public CallerNotAllowed(String m, int s, List<String> r, String d, List<List<String>> f, Long ra) { super(m, s, r, d, f, ra, null); }
    }
    /** 403: the key used up its daily or lifetime plan quota. */
    public static class QuotaExceeded extends LimitzzException {
        public QuotaExceeded(String m, int s, List<String> r, String d, List<List<String>> f, Long ra) { super(m, s, r, d, f, ra, null); }
    }
    /** 403: the account reached its cap on projects or policies (POLICY_LIMIT_REACHED). */
    public static class LimitReached extends LimitzzException {
        public LimitReached(String m, int s, List<String> r, String d, List<List<String>> f, Long ra) { super(m, s, r, d, f, ra, null); }
    }
    /** 404: no such policy or project. */
    public static class NotFound extends LimitzzException {
        public NotFound(String m, int s, List<String> r, String d, List<List<String>> f, Long ra) { super(m, s, r, d, f, ra, null); }
    }
    /** 409: a project or policy with that name or endpoint already exists. */
    public static class Conflict extends LimitzzException {
        public Conflict(String m, int s, List<String> r, String d, List<List<String>> f, Long ra) { super(m, s, r, d, f, ra, null); }
    }
    /** 400: rejected input; see fieldErrors. */
    public static class Validation extends LimitzzException {
        public Validation(String m, int s, List<String> r, String d, List<List<String>> f, Long ra) { super(m, s, r, d, f, ra, null); }
    }
    /** 429 on management or auto-creation (e.g. POLICY_CREATION_THROTTLED). */
    public static class Throttled extends LimitzzException {
        public Throttled(String m, int s, List<String> r, String d, List<List<String>> f, Long ra) { super(m, s, r, d, f, ra, null); }
    }
    /** Limitzz unreachable, timed out, or answered 5xx. */
    public static class Network extends LimitzzException {
        public Network(String m, int s, Throwable cause) { super(m, s, null, null, null, null, cause); }
    }
}
