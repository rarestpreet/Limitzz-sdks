package dev.limitzz.client;

import java.util.List;

/**
 * Answer of {@link LimitzzClient#check}.
 *
 * @param allowed           whether the request may proceed
 * @param remaining         requests left before the caller is limited (best effort when degraded)
 * @param limit             the caller's allowance (X-RateLimit-Limit), or null
 * @param resetSeconds      seconds until the allowance refills (X-RateLimit-Reset), or null
 * @param retryAfterSeconds on refusals: seconds to wait (Retry-After), or null
 * @param decisionId        identifier to quote in support requests and to send with feedback
 * @param reasons           reason codes; unknown (newer) codes are passed through unchanged
 * @param policyId          policy that decided
 * @param projectId         its project
 * @param created           the policy was created by this call (POLICY_CREATED)
 * @param degraded          not a normal decision: outage, timeout or plan quota (failMode applied)
 * @param error             why it is degraded, or null
 */
public record Decision(boolean allowed, long remaining, Long limit, Long resetSeconds, Long retryAfterSeconds,
                       String decisionId, List<String> reasons, String policyId, String projectId, boolean created,
                       boolean degraded, LimitzzException error) {

    public boolean hasReason(String code) {
        return reasons.contains(code);
    }
}
