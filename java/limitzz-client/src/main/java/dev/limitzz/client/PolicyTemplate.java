package dev.limitzz.client;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Settings of a policy (for createIfNotExist, policies.ensure and policies.create).
 *
 * <pre>{@code
 * PolicyTemplate.fixedWindow(100, Duration.ofMinutes(1)).perIp().failOpen()
 * PolicyTemplate.rate(10, Duration.ofSeconds(1)).burst(50).perUser()
 * }</pre>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PolicyTemplate(String algorithmType, Map<String, Object> algorithmConfig, Map<String, Object> keyStrategy,
                             String failMode) {

    public PolicyTemplate {
        Objects.requireNonNull(algorithmType, "algorithmType");
        Objects.requireNonNull(algorithmConfig, "algorithmConfig");
        keyStrategy = keyStrategy != null ? keyStrategy : Map.of("type", "IP");
        failMode = failMode != null ? failMode : "FAIL_OPEN";
    }

    /** At most {@code limit} requests per {@code window} (fixed window). Counted per IP until changed. */
    public static PolicyTemplate fixedWindow(long limit, Duration window) {
        return new PolicyTemplate("ANCHORED_WINDOW", Map.of("limit", limit, "windowMs", window.toMillis()), null, null);
    }

    /** {@code tokens} requests per {@code every}, with a burst equal to {@code tokens} (token bucket). */
    public static PolicyTemplate rate(int tokens, Duration every) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("capacity", (long) tokens);
        config.put("refillRate", tokens);
        config.put("refillIntervalMs", every.toMillis());
        config.put("ttlMs", Math.max(60_000L, every.toMillis() * 2));
        return new PolicyTemplate("TOKEN_BUCKET", config, null, null);
    }

    /** Token bucket only: the most requests allowed at once. */
    public PolicyTemplate burst(long capacity) {
        if (!"TOKEN_BUCKET".equals(algorithmType)) {
            throw new IllegalStateException("burst() applies to rate(...) templates only");
        }
        Map<String, Object> config = new LinkedHashMap<>(algorithmConfig);
        config.put("capacity", capacity);
        return new PolicyTemplate(algorithmType, config, keyStrategy, failMode);
    }

    public PolicyTemplate perIp() {
        return new PolicyTemplate(algorithmType, algorithmConfig, Map.of("type", "IP"), failMode);
    }

    public PolicyTemplate perUser() {
        return new PolicyTemplate(algorithmType, algorithmConfig, Map.of("type", "USER_ID"), failMode);
    }

    /** Count per combination, e.g. perFields("USER_ID", "IP"). */
    public PolicyTemplate perFields(String... fields) {
        return new PolicyTemplate(algorithmType, algorithmConfig, Map.of("type", "COMPOSITE", "fields", List.of(fields)), failMode);
    }

    public PolicyTemplate failOpen() {
        return new PolicyTemplate(algorithmType, algorithmConfig, keyStrategy, "FAIL_OPEN");
    }

    public PolicyTemplate failClosed() {
        return new PolicyTemplate(algorithmType, algorithmConfig, keyStrategy, "FAIL_CLOSED");
    }
}
