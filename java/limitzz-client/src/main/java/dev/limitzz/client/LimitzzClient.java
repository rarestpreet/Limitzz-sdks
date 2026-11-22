package dev.limitzz.client;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Limitzz client for Java 21 ({@code java.net.http}, Jackson; no Spring).
 *
 * <pre>{@code
 * LimitzzClient limitzz = LimitzzClient.builder()
 *         .apiKey(System.getenv("LIMITZZ_API_KEY"))
 *         .project("checkout-service")
 *         .createIfNotExist(true)
 *         .defaultPolicy(PolicyTemplate.fixedWindow(100, Duration.ofMinutes(1)).perIp())
 *         .build();
 *
 * Decision d = limitzz.check("/orders/{id}", CheckContext.builder().clientIp(ip).path(path).build());
 * if (!d.allowed()) { ... 429 with Retry-After d.retryAfterSeconds() ... }
 * limitzz.feedback(d.decisionId(), null, 200);
 * }</pre>
 *
 * check() never throws for availability problems (timeout, outage, plan quota): it answers from the fail mode and
 * marks the decision degraded. It throws {@link LimitzzException} subclasses for configuration problems (bad key,
 * missing permission, unknown policy without createIfNotExist, invalid template) that a retry would not fix.
 * Thread-safe; create one per application and {@link #close()} it on shutdown.
 */
public final class LimitzzClient implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger(LimitzzClient.class.getName());
    private static final String DEFAULT_BASE_URL = "https://limitzz.duckdns.org";
    private static final int MAX_MANAGEMENT_RETRIES = 2;

    private final String apiKey;
    private final String baseUrl;
    private final FailMode failMode;
    private final Duration timeout;
    private final Duration managementTimeout;
    private final boolean createIfNotExist;
    private final PolicyTemplate defaultPolicy;
    private final String projectName;
    private final HttpClient http;
    private final ObjectMapper json;
    private final ThreadPoolExecutor feedbackExecutor;
    private final AtomicLong feedbackDropped = new AtomicLong();
    private final Set<String> warned = ConcurrentHashMap.newKeySet();
    private final Consumer<String> warn;

    private volatile String projectId;
    private volatile boolean projectByNameOnly;

    private final Projects projects = new Projects();
    private final Policies policies = new Policies();

    private LimitzzClient(Builder b) {
        this.apiKey = Objects.requireNonNull(b.apiKey, "apiKey");
        this.baseUrl = (b.baseUrl != null ? b.baseUrl : DEFAULT_BASE_URL).replaceAll("/+$", "");
        this.failMode = b.failMode;
        this.timeout = b.timeout;
        this.managementTimeout = b.managementTimeout;
        this.createIfNotExist = b.createIfNotExist;
        this.defaultPolicy = b.defaultPolicy;
        this.projectName = b.projectName;
        this.projectId = b.projectId;
        this.warn = b.warn != null ? b.warn : LOG::warning;
        this.http = HttpClient.newBuilder().connectTimeout(b.connectTimeout).version(HttpClient.Version.HTTP_1_1).build();
        this.json = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        this.feedbackExecutor = new ThreadPoolExecutor(1, b.feedbackThreads, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(b.feedbackQueueSize), runnable -> {
                    Thread t = new Thread(runnable, "limitzz-feedback");
                    t.setDaemon(true);
                    return t;
                }, (runnable, executor) -> {
                    feedbackDropped.incrementAndGet();
                    warnOnce("feedback-full", "Limitzz: outcome report queue is full; dropping reports");
                });
    }

    public static Builder builder() {
        return new Builder();
    }

    public Projects projects() {
        return projects;
    }

    public Policies policies() {
        return policies;
    }

    // ---------------------------------------------------------------------------------------------- decisions

    /**
     * Asks whether a request to {@code endpoint} may proceed. Use the route template (/orders/{id}) as endpoint,
     * never the raw path, especially with createIfNotExist (each endpoint becomes a policy).
     */
    public Decision check(String endpoint, CheckContext context) {
        try {
            return checkAsync(endpoint, context).join();
        } catch (CompletionException ex) {
            if (ex.getCause() instanceof LimitzzException le) {
                throw le;
            }
            throw ex;
        }
    }

    public Decision check(String endpoint) {
        return check(endpoint, CheckContext.EMPTY);
    }

    /** Non-blocking variant of {@link #check(String, CheckContext)}. */
    public CompletableFuture<Decision> checkAsync(String endpoint, CheckContext context) {
        CheckContext ctx = context != null ? context : CheckContext.EMPTY;
        resolveProjectQuietly();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("endpoint", endpoint);
        putIfPresent(body, "clientIp", ctx.clientIp());
        putIfPresent(body, "userId", ctx.userId());
        putIfPresent(body, "path", ctx.path());
        putIfPresent(body, "deviceFingerprint", ctx.deviceFingerprint());
        putIfPresent(body, "customHeaders", ctx.customHeaders());
        if (projectId != null) {
            body.put("projectId", projectId);
        } else if (projectName != null) {
            body.put("projectName", projectName);
        }
        boolean create = ctx.createIfNotExist() != null ? ctx.createIfNotExist() : createIfNotExist;
        if (create) {
            body.put("createIfNotExist", true);
            PolicyTemplate template = ctx.policy() != null ? ctx.policy() : defaultPolicy;
            putIfPresent(body, "policy", template);
        }
        HttpRequest request;
        try {
            request = request("/v1/check", "POST", body, timeout);
        } catch (LimitzzException ex) {
            return CompletableFuture.failedFuture(ex);
        }
        return http.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .handle((response, error) -> {
                    if (error != null) {
                        return degraded(new LimitzzException.Network("Limitzz unreachable or too slow: " + rootMessage(error), 0, error));
                    }
                    return toDecisionOrThrow(endpoint, response);
                });
    }

    /**
     * Reports what happened to an allowed request (fire and forget, never blocks). Login routes: outcome; any route:
     * statusCode (404s feed enumeration detection). Each decision can be reported once, within 5 minutes.
     */
    public void feedback(String decisionId, FeedbackOutcome outcome, Integer statusCode) {
        if (decisionId == null || (outcome == null && statusCode == null)) {
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("decisionId", decisionId);
        putIfPresent(body, "outcome", outcome != null ? outcome.name() : null);
        putIfPresent(body, "statusCode", statusCode);
        feedbackExecutor.execute(() -> {
            try {
                send(request("/v1/feedback", "POST", body, managementTimeout));
            } catch (RuntimeException ignored) {
                // Reports are best effort
            }
        });
    }

    /** Public plan limits (projects, policies, checks per key). */
    public Map<String, Object> limits() {
        return call("/limits", "GET", null, true, new TypeReference<>() { });
    }

    /** Outcome reports dropped because the queue was full. */
    public long feedbackDropped() {
        return feedbackDropped.get();
    }

    /** The project id in use, once known. */
    public String currentProjectId() {
        return projectId;
    }

    /** Sends queued outcome reports (waits up to 5 seconds). */
    @Override
    public void close() {
        feedbackExecutor.shutdown();
        try {
            feedbackExecutor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    // ---------------------------------------------------------------------------------------------- management

    /** Projects of the key's account (needs the Manage permission). */
    public final class Projects {

        /** The project with this name, created if needed (idempotent; safe at every start-up). */
        public Project ensure(String name) {
            return call("/projects/by-name/" + encode(name), "PUT", null, true, new TypeReference<>() { });
        }

        public Project create(String name) {
            return call("/projects", "POST", Map.of("name", name), false, new TypeReference<>() { });
        }

        public Project get(String id) {
            return call("/projects/" + id, "GET", null, true, new TypeReference<>() { });
        }

        public Page<Project> list(int page, int size) {
            return call("/projects?page=" + page + "&size=" + size, "GET", null, true, new TypeReference<>() { });
        }

        public Project rename(String id, String name) {
            return call("/projects/" + id, "PUT", Map.of("name", name), true, new TypeReference<>() { });
        }
    }

    /** Policies of the key's account (needs the Manage permission). */
    public final class Policies {

        /** Creates a policy in a project (null = the client's project). */
        public Policy create(String projectId, String name, String endpoint, PolicyTemplate template) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("name", name);
            body.put("endpoint", endpoint);
            body.put("algorithmType", template.algorithmType());
            body.put("algorithmConfig", template.algorithmConfig());
            body.put("keyStrategy", template.keyStrategy());
            body.put("failMode", template.failMode());
            return call("/projects/" + requireProjectId(projectId) + "/policies", "POST", body, false, new TypeReference<>() { });
        }

        public Policy get(String policyId) {
            return call("/policies/" + policyId, "GET", null, true, new TypeReference<>() { });
        }

        /** Policies of a project (null = the client's project). */
        public Page<Policy> list(String projectId, String endpointFilter, int page, int size) {
            String q = "?page=" + page + "&size=" + size + (endpointFilter != null ? "&endpoint=" + encode(endpointFilter) : "");
            return call("/projects/" + requireProjectId(projectId) + "/policies" + q, "GET", null, true, new TypeReference<>() { });
        }

        public Policy update(String policyId, String name, String endpoint, PolicyTemplate template) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("name", name);
            body.put("endpoint", endpoint);
            body.put("algorithmType", template.algorithmType());
            body.put("algorithmConfig", template.algorithmConfig());
            body.put("keyStrategy", template.keyStrategy());
            body.put("failMode", template.failMode());
            return call("/policies/" + policyId, "PUT", body, true, new TypeReference<>() { });
        }

        /** ACTIVE or INACTIVE. */
        public Policy setStatus(String policyId, String status) {
            return call("/policies/" + policyId + "/status?status=" + encode(status), "PATCH", null, true, new TypeReference<>() { });
        }

        /**
         * Declares a policy in code: the existing policy for {@code endpoint} in the project, or a new one from
         * {@code template}. An existing policy is never changed.
         */
        public Ensured ensure(String projectId, String endpoint, PolicyTemplate template) {
            String id = requireProjectId(projectId);
            Policy existing = findByEndpoint(id, endpoint);
            if (existing != null) {
                return new Ensured(existing, false, differs(template, existing));
            }
            String name = ("sdk: " + endpoint).length() > 150 ? ("sdk: " + endpoint).substring(0, 150) : "sdk: " + endpoint;
            try {
                return new Ensured(create(id, name, endpoint, template), true, false);
            } catch (LimitzzException.Conflict race) {
                Policy winner = findByEndpoint(id, endpoint);
                if (winner == null) {
                    throw race;
                }
                return new Ensured(winner, false, differs(template, winner));
            }
        }

        private Policy findByEndpoint(String projectId, String endpoint) {
            for (int page = 0; page < 50; page++) {
                Page<Policy> result = list(projectId, endpoint, page, 100);
                for (Policy p : result.content()) {
                    if (endpoint.equals(p.endpoint()) && !"TERMINATED".equals(p.status())) {
                        return p;
                    }
                }
                if (page + 1 >= result.totalPages()) {
                    return null;
                }
            }
            return null;
        }
    }

    /** Result of {@link Policies#ensure}: templateIgnored is true when the existing policy differs from the template. */
    public record Ensured(Policy policy, boolean created, boolean templateIgnored) {
    }

    // ---------------------------------------------------------------------------------------------- internals

    private Decision toDecisionOrThrow(String endpoint, HttpResponse<String> response) {
        JsonNode body = parse(response.body());
        int status = response.statusCode();
        if ((status == 200 || status == 429) && body != null && body.has("allowed")) {
            List<String> reasons = strings(body.get("reasons"));
            String decidedProject = text(body, "projectId");
            if (decidedProject != null && projectId == null && projectName != null) {
                projectId = decidedProject;
            }
            if ("ignored".equals(response.headers().firstValue("X-Limitzz-Policy-Template").orElse(null))) {
                warnOnce("drift:" + endpoint, "Limitzz: the policy for " + endpoint
                        + " already exists with other settings; your template was ignored");
            }
            return new Decision(body.path("allowed").asBoolean(),
                    header(response, "X-RateLimit-Remaining") != null ? header(response, "X-RateLimit-Remaining") : body.path("remaining").asLong(0),
                    header(response, "X-RateLimit-Limit"), header(response, "X-RateLimit-Reset"), header(response, "Retry-After"),
                    text(body, "decisionId"), reasons, text(body, "policyId"), decidedProject, reasons.contains("POLICY_CREATED"),
                    "true".equals(response.headers().firstValue("X-RateLimit-Degraded").orElse(null)), null);
        }
        LimitzzException error = errorFrom(status, body, header(response, "Retry-After"));
        if (error instanceof LimitzzException.QuotaExceeded || error instanceof LimitzzException.Network) {
            warnOnce("degraded:" + error.getClass().getSimpleName(), "Limitzz: " + error.getMessage()
                    + " (answering from fail mode " + failMode + ")");
            return degraded(error);
        }
        throw error;
    }

    private Decision degraded(LimitzzException error) {
        boolean allowed = failMode == FailMode.OPEN;
        return new Decision(allowed, allowed ? 1 : 0, null, null, allowed ? null : 5L, null, List.of(), null, null, false, true, error);
    }

    private void resolveProjectQuietly() {
        if (projectId != null || projectName == null || projectByNameOnly) {
            return;
        }
        try {
            projectId = projects.ensure(projectName).id();
        } catch (LimitzzException.Scope ex) {
            projectByNameOnly = true;
            warnOnce("project-scope", "Limitzz: the API key cannot create projects; checks look up project '"
                    + projectName + "' by name");
        } catch (LimitzzException ex) {
            warnOnce("project-resolve", "Limitzz: could not resolve project '" + projectName + "': " + ex.getMessage());
        }
    }

    private String requireProjectId(String explicit) {
        if (explicit != null) {
            return explicit;
        }
        resolveProjectQuietly();
        if (projectId == null) {
            throw new LimitzzException("No project: pass a projectId, or configure project(name) with a Manage key",
                    0, null, null, null, null, null);
        }
        return projectId;
    }

    private <T> T call(String path, String method, Object body, boolean idempotent, TypeReference<T> type) {
        for (int attempt = 0; ; attempt++) {
            HttpResponse<String> response;
            try {
                response = send(request(path, method, body, managementTimeout));
            } catch (LimitzzException.Network ex) {
                if (idempotent && attempt < MAX_MANAGEMENT_RETRIES) {
                    sleep(backoffMs(attempt));
                    continue;
                }
                throw ex;
            }
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                try {
                    return json.readValue(response.body(), type);
                } catch (Exception ex) {
                    throw new LimitzzException("Unexpected response from " + path + ": " + ex.getMessage(), status, null, null, null, null, ex);
                }
            }
            Long retryAfter = header(response, "Retry-After");
            if (idempotent && (status == 429 || status == 503) && attempt < MAX_MANAGEMENT_RETRIES) {
                sleep(retryAfter != null ? Math.min(retryAfter, 30) * 1000 : backoffMs(attempt));
                continue;
            }
            throw errorFrom(status, parse(response.body()), retryAfter);
        }
    }

    private HttpResponse<String> send(HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new LimitzzException.Network("Interrupted while calling Limitzz", 0, ex);
        } catch (Exception ex) {
            throw new LimitzzException.Network("Limitzz unreachable or too slow: " + rootMessage(ex), 0, ex);
        }
    }

    private HttpRequest request(String path, String method, Object body, Duration requestTimeout) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(requestTimeout)
                .header("X-API-Key", apiKey)
                .header("Accept", "application/json");
        if (body != null) {
            try {
                builder.header("Content-Type", "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
            } catch (Exception ex) {
                throw new LimitzzException("Could not encode request: " + ex.getMessage(), 0, null, null, null, null, ex);
            }
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return builder.build();
    }

    private LimitzzException errorFrom(int status, JsonNode body, Long retryAfter) {
        String message = body != null && body.hasNonNull("message") ? body.get("message").asText() : "Limitzz answered HTTP " + status;
        String error = body != null ? text(body, "error") : null;
        List<String> reasons = body != null ? strings(body.get("reasons")) : List.of();
        String decisionId = body != null ? text(body, "decisionId") : null;
        List<List<String>> fields = new ArrayList<>();
        if (body != null && body.get("fieldErrors") != null && body.get("fieldErrors").isArray()) {
            body.get("fieldErrors").forEach(e -> {
                if (e.isArray() && e.size() >= 2) {
                    fields.add(List.of(e.get(0).asText(), e.get(1).asText()));
                }
            });
        }
        return switch (status) {
            case 400 -> new LimitzzException.Validation(message, status, reasons, decisionId, fields, retryAfter);
            case 401 -> new LimitzzException.Authentication(message, status, reasons, decisionId, fields, retryAfter);
            case 403 -> {
                if (reasons.contains("API_KEY_SCOPE") || message.contains("MANAGE scope")) {
                    yield new LimitzzException.Scope(message, status, reasons, decisionId, fields, retryAfter);
                }
                if (reasons.contains("POLICY_LIMIT_REACHED") || "Limit Reached".equals(error)) {
                    yield new LimitzzException.LimitReached(message, status, reasons, decisionId, fields, retryAfter);
                }
                if (reasons.contains("CALLER_IP_NOT_ALLOWED") || message.toLowerCase().contains("calling ip")) {
                    yield new LimitzzException.CallerNotAllowed(message, status, reasons, decisionId, fields, retryAfter);
                }
                if ((error + " " + message).toLowerCase().contains("quota")) {
                    yield new LimitzzException.QuotaExceeded(message, status, reasons, decisionId, fields, retryAfter);
                }
                yield new LimitzzException(message, status, reasons, decisionId, fields, retryAfter, null);
            }
            case 404 -> new LimitzzException.NotFound(message, status, reasons, decisionId, fields, retryAfter);
            case 409 -> new LimitzzException.Conflict(message, status, reasons, decisionId, fields, retryAfter);
            case 429 -> new LimitzzException.Throttled(message, status, reasons, decisionId, fields, retryAfter);
            default -> status >= 500
                    ? new LimitzzException.Network(message, status, null)
                    : new LimitzzException(message, status, reasons, decisionId, fields, retryAfter, null);
        };
    }

    private boolean differs(PolicyTemplate template, Policy policy) {
        return !Objects.equals(template.algorithmType(), policy.algorithmType())
                || !Objects.equals(template.failMode(), policy.failMode())
                || !json.valueToTree(template.algorithmConfig()).equals(json.valueToTree(policy.algorithmConfig()))
                || !normalizedStrategy(template.keyStrategy()).equals(normalizedStrategy(policy.keyStrategy()));
    }

    /** USER and USER_ID (and the other aliases) mean the same strategy. */
    private JsonNode normalizedStrategy(Map<String, Object> strategy) {
        Map<String, Object> copy = new LinkedHashMap<>(strategy != null ? strategy : Map.of());
        Object type = copy.get("type");
        if ("USER".equals(type)) copy.put("type", "USER_ID");
        if ("API_NAME".equals(type)) copy.put("type", "ENDPOINT");
        if ("CUSTOM".equals(type)) copy.put("type", "COMPOSITE");
        copy.values().removeIf(v -> v == null || (v instanceof List<?> l && l.isEmpty()));
        return json.valueToTree(copy);
    }

    private JsonNode parse(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            return json.readTree(body);
        } catch (Exception ex) {
            return null; // not JSON (a proxy page): the status decides
        }
    }

    private void warnOnce(String key, String message) {
        if (warned.add(key)) {
            warn.accept(message);
        }
    }

    private static Long header(HttpResponse<?> response, String name) {
        return response.headers().firstValue(name).filter(v -> v.trim().matches("\\d+")).map(v -> Long.parseLong(v.trim())).orElse(null);
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v != null && !v.isNull() ? v.asText() : null;
    }

    private static List<String> strings(JsonNode node) {
        List<String> out = new ArrayList<>();
        if (node != null && node.isArray()) {
            node.forEach(n -> out.add(n.asText()));
        }
        return List.copyOf(out);
    }

    private static void putIfPresent(Map<String, Object> map, String key, Object value) {
        if (value != null) {
            map.put(key, value);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String rootMessage(Throwable error) {
        Throwable t = error;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
    }

    private static long backoffMs(int attempt) {
        return Math.min(2000, 200L << attempt) + (long) (Math.random() * 100);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /** Builder; only apiKey is required. */
    public static final class Builder {
        private String apiKey;
        private String baseUrl;
        private String projectName;
        private String projectId;
        private boolean createIfNotExist;
        private PolicyTemplate defaultPolicy;
        private FailMode failMode = FailMode.OPEN;
        private Duration timeout = Duration.ofMillis(300);
        private Duration connectTimeout = Duration.ofMillis(500);
        private Duration managementTimeout = Duration.ofSeconds(5);
        private int feedbackQueueSize = 1000;
        private int feedbackThreads = 4;
        private Consumer<String> warn;

        /** API key from Key Studio; give it the Manage permission to create projects and policies from code. */
        public Builder apiKey(String v) { this.apiKey = v; return this; }
        /** Default https://limitzz.duckdns.org; your own URL for a self-hosted server. */
        public Builder baseUrl(String v) { this.baseUrl = v; return this; }
        /** Project by name (recommended; found or created once with a Manage key, else looked up by name). */
        public Builder project(String name) { this.projectName = name; return this; }
        /** Project by id. */
        public Builder projectId(String id) { this.projectId = id; return this; }
        /** Send createIfNotExist on every check (needs Manage and auto-creation switched on for the account). */
        public Builder createIfNotExist(boolean v) { this.createIfNotExist = v; return this; }
        /** Template for policies created on first use. */
        public Builder defaultPolicy(PolicyTemplate v) { this.defaultPolicy = v; return this; }
        /** Default OPEN. */
        public Builder failMode(FailMode v) { this.failMode = Objects.requireNonNull(v); return this; }
        /** check() timeout; default 300 ms. */
        public Builder timeout(Duration v) { this.timeout = v; return this; }
        public Builder connectTimeout(Duration v) { this.connectTimeout = v; return this; }
        /** Management and feedback timeout; default 5 s. */
        public Builder managementTimeout(Duration v) { this.managementTimeout = v; return this; }
        public Builder feedbackQueueSize(int v) { this.feedbackQueueSize = v; return this; }
        public Builder feedbackThreads(int v) { this.feedbackThreads = v; return this; }
        /** Where one-time warnings go; default java.util.logging. */
        public Builder warnings(Consumer<String> v) { this.warn = v; return this; }

        public LimitzzClient build() {
            return new LimitzzClient(this);
        }
    }
}
