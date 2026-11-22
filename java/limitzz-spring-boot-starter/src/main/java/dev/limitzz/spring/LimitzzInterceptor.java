package dev.limitzz.spring;

import dev.limitzz.client.CheckContext;
import dev.limitzz.client.Decision;
import dev.limitzz.client.FeedbackOutcome;
import dev.limitzz.client.LimitzzClient;
import dev.limitzz.client.LimitzzException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Checks every handled request against Limitzz. Runs after handler mapping, so the endpoint is the matched route
 * template (/orders/{id}) and never a raw path; that makes createIfNotExist safe. Allowed requests get their status
 * code (and any recorded login outcome) reported when they complete.
 */
public class LimitzzInterceptor implements HandlerInterceptor {

    private static final Logger LOG = Logger.getLogger(LimitzzInterceptor.class.getName());
    private static final Pattern DEVICE_SIGNAL = Pattern.compile("ds1\\.[0-9a-f]{64}");

    private final LimitzzClient client;
    private final LimitzzProperties properties;
    private final LimitzzUserIdResolver userIdResolver;
    private final Set<String> warned = ConcurrentHashMap.newKeySet();

    public LimitzzInterceptor(LimitzzClient client, LimitzzProperties properties, LimitzzUserIdResolver userIdResolver) {
        this.client = client;
        this.properties = properties;
        this.userIdResolver = userIdResolver;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        boolean template = pattern instanceof String;
        String endpoint = template ? (String) pattern : request.getRequestURI();

        String device = request.getHeader(properties.getDeviceSignalsHeader());
        CheckContext context = CheckContext.builder()
                .clientIp(request.getRemoteAddr())
                .userId(userIdResolver != null ? userIdResolver.resolve(request) : null)
                .path(request.getRequestURI())
                .deviceFingerprint(device != null && DEVICE_SIGNAL.matcher(device).matches() ? device : null)
                // Never create policies from raw paths: one policy per URL would follow
                .createIfNotExist(template ? null : Boolean.FALSE)
                .build();

        Decision decision;
        try {
            decision = client.check(endpoint, context);
        } catch (LimitzzException ex) {
            // Configuration problem (bad key, missing permission, unknown policy): keep serving, warn once
            if (warned.add(ex.getClass().getName())) {
                LOG.warning("Limitzz check skipped: " + ex.getMessage());
            }
            return true;
        }
        request.setAttribute(LimitzzReport.DECISION_ATTRIBUTE, decision);

        if (decision.limit() != null) {
            response.setHeader("X-RateLimit-Limit", String.valueOf(decision.limit()));
        }
        response.setHeader("X-RateLimit-Remaining", String.valueOf(Math.max(0, decision.remaining())));
        if (decision.resetSeconds() != null) {
            response.setHeader("X-RateLimit-Reset", String.valueOf(decision.resetSeconds()));
        }
        if (decision.allowed()) {
            return true;
        }
        if (decision.retryAfterSeconds() != null) {
            response.setHeader("Retry-After", String.valueOf(decision.retryAfterSeconds()));
        }
        response.setStatus(429);
        response.setContentType("application/json");
        response.getOutputStream().write(("{\"error\":\"Too Many Requests\",\"message\":\"Rate limit exceeded. Retry later.\","
                + "\"retryAfter\":" + decision.retryAfterSeconds() + ",\"decisionId\":"
                + (decision.decisionId() != null ? "\"" + decision.decisionId() + "\"" : "null")
                + ",\"reasons\":[" + String.join(",", decision.reasons().stream()
                        .map(r -> "\"" + r.replaceAll("[^A-Z0-9_]", "") + "\"").toList()) + "]}")
                .getBytes(StandardCharsets.UTF_8));
        return false;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        Decision decision = LimitzzReport.decision(request);
        if (decision == null || !decision.allowed() || decision.degraded() || decision.decisionId() == null) {
            return;
        }
        Object outcome = request.getAttribute(LimitzzReport.OUTCOME_ATTRIBUTE);
        Integer status = properties.isReportStatus() ? response.getStatus() : null;
        if (outcome instanceof FeedbackOutcome o) {
            client.feedback(decision.decisionId(), o, status);
        } else if (status != null) {
            client.feedback(decision.decisionId(), null, status);
        }
    }
}
