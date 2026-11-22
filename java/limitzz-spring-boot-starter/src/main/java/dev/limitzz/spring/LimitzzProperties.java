package dev.limitzz.spring;

import dev.limitzz.client.FailMode;
import dev.limitzz.client.PolicyTemplate;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Configuration under {@code limitzz.*}:
 *
 * <pre>
 * limitzz:
 *   api-key: ${LIMITZZ_API_KEY}
 *   project: checkout-service
 *   create-if-not-exist: true
 *   default-policy: { type: fixed-window, limit: 100, window: 1m, per: ip }
 *   policies:
 *     - endpoint: /orders/{id}
 *       type: rate, limit: 10, window: 1s, burst: 50, per: user
 * </pre>
 */
@ConfigurationProperties(prefix = "limitzz")
public class LimitzzProperties {

    /** Turn the interceptor off without removing the dependency. */
    private boolean enabled = true;
    private String apiKey;
    private String baseUrl;
    /** Project by name (found or created at start-up with a Manage key). */
    private String project;
    private String projectId;
    private boolean createIfNotExist;
    private FailMode failMode = FailMode.OPEN;
    private Duration timeout = Duration.ofMillis(300);
    private Duration managementTimeout = Duration.ofSeconds(5);
    /** Paths the interceptor applies to (Spring path patterns). */
    private List<String> includePatterns = new ArrayList<>(List.of("/**"));
    private List<String> excludePatterns = new ArrayList<>(List.of("/actuator/**", "/error"));
    /** Report response status codes to /v1/feedback (404s feed enumeration detection). */
    private boolean reportStatus = true;
    /** Header with the browser's device summary (@limitzz/device-signals). */
    private String deviceSignalsHeader = "X-Device-Signals";
    /** Header carrying your user id, when you do not register a LimitzzUserIdResolver bean. Empty = none. */
    private String userIdHeader = "";
    /** Fail start-up when declared policies cannot be ensured (default: log and continue). */
    private boolean failOnStartupError;
    private Template defaultPolicy;
    private List<DeclaredPolicy> policies = new ArrayList<>();

    /** A policy template in configuration form. */
    public static class Template {
        /** fixed-window or rate. */
        private String type = "fixed-window";
        private long limit = 100;
        private Duration window = Duration.ofMinutes(1);
        /** rate only: most requests at once (default: limit). */
        private Long burst;
        /** ip, user, or a comma-separated combination such as user,ip. */
        private String per = "ip";
        /** open or closed. */
        private String onOutage = "open";

        public PolicyTemplate toTemplate() {
            PolicyTemplate t;
            if ("rate".equalsIgnoreCase(type)) {
                t = PolicyTemplate.rate((int) limit, window);
                if (burst != null) {
                    t = t.burst(burst);
                }
            } else {
                t = PolicyTemplate.fixedWindow(limit, window);
            }
            String p = per.trim().toLowerCase();
            if (p.equals("ip")) {
                t = t.perIp();
            } else if (p.equals("user")) {
                t = t.perUser();
            } else {
                t = t.perFields(java.util.Arrays.stream(p.split(","))
                        .map(String::trim).map(f -> Map.of("user", "USER_ID", "ip", "IP", "endpoint", "ENDPOINT").getOrDefault(f, f.toUpperCase()))
                        .toArray(String[]::new));
            }
            return "closed".equalsIgnoreCase(onOutage) ? t.failClosed() : t.failOpen();
        }

        public String getType() { return type; }
        public void setType(String type) { this.type = type; }
        public long getLimit() { return limit; }
        public void setLimit(long limit) { this.limit = limit; }
        public Duration getWindow() { return window; }
        public void setWindow(Duration window) { this.window = window; }
        public Long getBurst() { return burst; }
        public void setBurst(Long burst) { this.burst = burst; }
        public String getPer() { return per; }
        public void setPer(String per) { this.per = per; }
        public String getOnOutage() { return onOutage; }
        public void setOnOutage(String onOutage) { this.onOutage = onOutage; }
    }

    /** A policy ensured at start-up: endpoint plus template fields. */
    public static class DeclaredPolicy extends Template {
        private String endpoint;

        public String getEndpoint() { return endpoint; }
        public void setEndpoint(String endpoint) { this.endpoint = endpoint; }
    }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getApiKey() { return apiKey; }
    public void setApiKey(String apiKey) { this.apiKey = apiKey; }
    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
    public String getProject() { return project; }
    public void setProject(String project) { this.project = project; }
    public String getProjectId() { return projectId; }
    public void setProjectId(String projectId) { this.projectId = projectId; }
    public boolean isCreateIfNotExist() { return createIfNotExist; }
    public void setCreateIfNotExist(boolean createIfNotExist) { this.createIfNotExist = createIfNotExist; }
    public FailMode getFailMode() { return failMode; }
    public void setFailMode(FailMode failMode) { this.failMode = failMode; }
    public Duration getTimeout() { return timeout; }
    public void setTimeout(Duration timeout) { this.timeout = timeout; }
    public Duration getManagementTimeout() { return managementTimeout; }
    public void setManagementTimeout(Duration managementTimeout) { this.managementTimeout = managementTimeout; }
    public List<String> getIncludePatterns() { return includePatterns; }
    public void setIncludePatterns(List<String> includePatterns) { this.includePatterns = includePatterns; }
    public List<String> getExcludePatterns() { return excludePatterns; }
    public void setExcludePatterns(List<String> excludePatterns) { this.excludePatterns = excludePatterns; }
    public boolean isReportStatus() { return reportStatus; }
    public void setReportStatus(boolean reportStatus) { this.reportStatus = reportStatus; }
    public String getDeviceSignalsHeader() { return deviceSignalsHeader; }
    public void setDeviceSignalsHeader(String deviceSignalsHeader) { this.deviceSignalsHeader = deviceSignalsHeader; }
    public String getUserIdHeader() { return userIdHeader; }
    public void setUserIdHeader(String userIdHeader) { this.userIdHeader = userIdHeader; }
    public boolean isFailOnStartupError() { return failOnStartupError; }
    public void setFailOnStartupError(boolean failOnStartupError) { this.failOnStartupError = failOnStartupError; }
    public Template getDefaultPolicy() { return defaultPolicy; }
    public void setDefaultPolicy(Template defaultPolicy) { this.defaultPolicy = defaultPolicy; }
    public List<DeclaredPolicy> getPolicies() { return policies; }
    public void setPolicies(List<DeclaredPolicy> policies) { this.policies = policies; }
}
