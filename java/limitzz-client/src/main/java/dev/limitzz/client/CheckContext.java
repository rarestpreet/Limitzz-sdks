package dev.limitzz.client;

import java.util.Map;

/**
 * Who is calling: all fields optional. Build with {@code CheckContext.builder().clientIp(ip).userId(id).build()}.
 *
 * @param clientIp          the end user's IP (not your load balancer's)
 * @param userId            your user's id; for login routes, the username being tried
 * @param path              the concrete path (e.g. /orders/1003) when the endpoint is a template
 * @param deviceFingerprint ds1.&lt;64 hex&gt; from the browser device-signals package (opted-in accounts)
 * @param customHeaders     extra values for custom key strategies
 * @param createIfNotExist  overrides the client setting for this call (null = client setting)
 * @param policy            template if this endpoint's policy gets created (null = client default)
 */
public record CheckContext(String clientIp, String userId, String path, String deviceFingerprint,
                           Map<String, String> customHeaders, Boolean createIfNotExist, PolicyTemplate policy) {

    public static final CheckContext EMPTY = new CheckContext(null, null, null, null, null, null, null);

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private String clientIp;
        private String userId;
        private String path;
        private String deviceFingerprint;
        private Map<String, String> customHeaders;
        private Boolean createIfNotExist;
        private PolicyTemplate policy;

        public Builder clientIp(String v) { this.clientIp = v; return this; }
        public Builder userId(String v) { this.userId = v; return this; }
        public Builder path(String v) { this.path = v; return this; }
        public Builder deviceFingerprint(String v) { this.deviceFingerprint = v; return this; }
        public Builder customHeaders(Map<String, String> v) { this.customHeaders = v; return this; }
        public Builder createIfNotExist(Boolean v) { this.createIfNotExist = v; return this; }
        public Builder policy(PolicyTemplate v) { this.policy = v; return this; }

        public CheckContext build() {
            return new CheckContext(clientIp, userId, path, deviceFingerprint, customHeaders, createIfNotExist, policy);
        }
    }
}
