package dev.limitzz.client;

/**
 * Outcome of an allowed request, reported with {@link LimitzzClient#feedback}. Mirrors the server's closed list;
 * the server rejects unknown values. Authentication codes tell Limitzz more than a status code can (an unknown user
 * points to a stolen combo list, a wrong password on a real account to brute force), and they count as login
 * attempts even on routes Limitzz does not recognise as login routes.
 */
public enum FeedbackOutcome {
    /** Generic success (on a login route: correct credentials). */
    SUCCESS,
    /** Generic failure (on a login route: wrong credentials). */
    FAILURE,
    /** Correct credentials. */
    LOGIN_SUCCESS,
    /** No account with that username or email. */
    LOGIN_FAILED_UNKNOWN_USER,
    /** The account exists; the password was wrong. */
    LOGIN_FAILED_BAD_PASSWORD,
    /** Your application's own lockout was triggered for the account. */
    ACCOUNT_LOCKED,
    /** A second factor (authenticator app, security key, push approval) was wrong or rejected. */
    MFA_FAILED,
    /** A one-time code (SMS, email) was wrong or expired. */
    OTP_FAILED,
    /** A password-reset message was sent. */
    PASSWORD_RESET_REQUESTED
}
