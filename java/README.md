# Limitzz for Java

Maven modules (Java 21):

| Module | What |
| :--- | :--- |
| `limitzz-client` | Client on `java.net.http` and Jackson (no Spring): decisions, outcome reports, projects and policies |
| `limitzz-spring-boot-starter` | Auto-configured client, Spring MVC interceptor, policies declared in `application.yml` |
| `examples/spring-app` | Example API used by the k6 end-to-end checks |

```bash
mvn -q package
LIMITZZ_API_KEY=... LIMITZZ_BASE_URL=http://localhost:8081 java -jar examples/spring-app/target/limitzz-example-spring-0.1.0.jar
```

## Client

```java
LimitzzClient limitzz = LimitzzClient.builder()
        .apiKey(System.getenv("LIMITZZ_API_KEY"))       // Manage permission for projects / policies / createIfNotExist
        .project("checkout-service")                    // found or created once
        .createIfNotExist(true)
        .defaultPolicy(PolicyTemplate.fixedWindow(100, Duration.ofMinutes(1)).perIp())
        .build();

Decision d = limitzz.check("/orders/{id}", CheckContext.builder().clientIp(ip).userId(user).path(path).build());
if (!d.allowed()) { /* 429, Retry-After: d.retryAfterSeconds() */ }
limitzz.feedback(d.decisionId(), null, 200);            // fire and forget

limitzz.policies().ensure(null, "/checkout", PolicyTemplate.rate(10, Duration.ofSeconds(1)).burst(50).perUser());
```

`checkAsync` returns a `CompletableFuture<Decision>`. `check()` answers degraded decisions (fail mode, default OPEN)
for outages, timeouts and plan quota, and throws `LimitzzException` subclasses (`Authentication`, `Scope`,
`CallerNotAllowed`, `LimitReached`, `NotFound`, `Validation`, `Throttled`) for configuration problems.
`close()` sends queued outcome reports.

## Spring Boot starter

```yaml
limitzz:
  api-key: ${LIMITZZ_API_KEY}
  project: checkout-service
  create-if-not-exist: true
  default-policy: { type: fixed-window, limit: 100, window: 1m, per: ip }
  policies:                       # ensured at start-up; existing policies are kept as they are
    - { endpoint: /checkout, type: rate, limit: 10, window: 1s, burst: 50, per: user }
  exclude-patterns: [/actuator/**, /error]
```

* The interceptor runs after handler mapping, so the endpoint is the matched pattern (`/orders/{id}`).
* Blocked requests: `429` with `Retry-After`, `X-RateLimit-*` and a JSON body with `reasons`.
* Status codes are reported automatically; record login outcomes with
  `LimitzzReport.outcome(request, FeedbackOutcome.FAILURE)` (a 401 / 403 on a login route already counts as a
  failure). `LimitzzReport.decision(request)` gives the decision.
* User id: register a `LimitzzUserIdResolver` bean, or set `limitzz.user-id-header`.
* Client IP: `request.getRemoteAddr()`; set `server.forward-headers-strategy` behind a proxy.
