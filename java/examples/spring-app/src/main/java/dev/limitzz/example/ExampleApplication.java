package dev.limitzz.example;

import dev.limitzz.client.Decision;
import dev.limitzz.client.FeedbackOutcome;
import dev.limitzz.spring.LimitzzReport;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Example: a Spring Boot API protected by Limitzz through the starter. No Limitzz code in the controllers except
 * the login outcome; the interceptor checks every route by its template and reports status codes.
 * The k6 workload drives this app (SDK_JAVA_URL) to verify the SDK end to end.
 */
@SpringBootApplication
@RestController
public class ExampleApplication {

    /** Demo accounts; any other username is unknown. */
    private static final Set<String> ACCOUNTS = Set.of("alice@example.test", "bob@example.test");

    public static void main(String[] args) {
        SpringApplication.run(ExampleApplication.class, args);
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "ok");
    }

    /** Policy created on first use from the route template /orders/{id}; odd ids answer 404 (reported). */
    @GetMapping("/orders/{id}")
    public ResponseEntity<Map<String, Object>> order(@PathVariable long id, HttpServletRequest request) {
        return ResponseEntity.status(id % 2 == 1 ? 404 : 200).body(Map.of("id", id, "limitzz", summary(request)));
    }

    /** Policy declared in application.yml. */
    @GetMapping("/catalog")
    public Map<String, Object> catalog(HttpServletRequest request) {
        return Map.of("items", List.of("a", "b"), "limitzz", summary(request));
    }

    @PostMapping("/login")
    public ResponseEntity<Map<String, Object>> login(@RequestBody Map<String, String> body, HttpServletRequest request) {
        boolean known = ACCOUNTS.contains(body.get("username"));
        boolean ok = known && "correct-horse".equals(body.get("password"));
        LimitzzReport.outcome(request, ok ? FeedbackOutcome.LOGIN_SUCCESS
                : known ? FeedbackOutcome.LOGIN_FAILED_BAD_PASSWORD : FeedbackOutcome.LOGIN_FAILED_UNKNOWN_USER);
        return ResponseEntity.status(ok ? 200 : 401).body(Map.of("ok", ok, "limitzz", summary(request)));
    }

    private static Map<String, Object> summary(HttpServletRequest request) {
        Decision d = LimitzzReport.decision(request);
        Map<String, Object> out = new LinkedHashMap<>();
        if (d != null) {
            out.put("decisionId", d.decisionId());
            out.put("policyId", d.policyId());
            out.put("projectId", d.projectId());
            out.put("reasons", d.reasons());
            out.put("created", d.created());
            out.put("degraded", d.degraded());
        }
        return out;
    }
}
