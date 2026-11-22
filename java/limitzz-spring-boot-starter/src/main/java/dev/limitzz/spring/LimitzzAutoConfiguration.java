package dev.limitzz.spring;

import dev.limitzz.client.LimitzzClient;
import dev.limitzz.client.LimitzzException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.logging.Logger;

/**
 * Creates a {@link LimitzzClient} from {@code limitzz.*} (when {@code limitzz.api-key} is set), registers the
 * request interceptor for Spring MVC apps, and ensures the policies declared in configuration at start-up.
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "limitzz", name = "api-key")
@EnableConfigurationProperties(LimitzzProperties.class)
public class LimitzzAutoConfiguration {

    private static final Logger LOG = Logger.getLogger(LimitzzAutoConfiguration.class.getName());

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    public LimitzzClient limitzzClient(LimitzzProperties p) {
        LimitzzClient.Builder builder = LimitzzClient.builder()
                .apiKey(p.getApiKey())
                .createIfNotExist(p.isCreateIfNotExist())
                .failMode(p.getFailMode())
                .timeout(p.getTimeout())
                .managementTimeout(p.getManagementTimeout());
        if (p.getBaseUrl() != null) builder.baseUrl(p.getBaseUrl());
        if (p.getProject() != null) builder.project(p.getProject());
        if (p.getProjectId() != null) builder.projectId(p.getProjectId());
        if (p.getDefaultPolicy() != null) builder.defaultPolicy(p.getDefaultPolicy().toTemplate());
        return builder.build();
    }

    /** Ensures {@code limitzz.policies} exist (existing policies are kept as they are). */
    @Bean
    public ApplicationRunner limitzzPolicyDeclarations(LimitzzClient client, LimitzzProperties p) {
        return args -> {
            for (LimitzzProperties.DeclaredPolicy declared : p.getPolicies()) {
                try {
                    LimitzzClient.Ensured ensured = client.policies().ensure(null, declared.getEndpoint(), declared.toTemplate());
                    LOG.info("Limitzz policy " + declared.getEndpoint() + ": " + (ensured.created() ? "created" : "existing")
                            + (ensured.templateIgnored() ? " (differs from configuration; kept as it is)" : ""));
                } catch (LimitzzException ex) {
                    if (p.isFailOnStartupError()) {
                        throw ex;
                    }
                    LOG.warning("Limitzz policy " + declared.getEndpoint() + " not ensured: " + ex.getMessage());
                }
            }
        };
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(WebMvcConfigurer.class)
    @ConditionalOnProperty(prefix = "limitzz", name = "enabled", matchIfMissing = true)
    static class WebMvc implements WebMvcConfigurer {

        private final LimitzzClient client;
        private final LimitzzProperties properties;
        private final ObjectProvider<LimitzzUserIdResolver> userIdResolver;

        WebMvc(LimitzzClient client, LimitzzProperties properties, ObjectProvider<LimitzzUserIdResolver> userIdResolver) {
            this.client = client;
            this.properties = properties;
            this.userIdResolver = userIdResolver;
        }

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            LimitzzUserIdResolver resolver = userIdResolver.getIfAvailable(() -> properties.getUserIdHeader().isBlank()
                    ? null : request -> request.getHeader(properties.getUserIdHeader()));
            registry.addInterceptor(new LimitzzInterceptor(client, properties, resolver))
                    .addPathPatterns(properties.getIncludePatterns())
                    .excludePathPatterns(properties.getExcludePatterns());
        }
    }
}
