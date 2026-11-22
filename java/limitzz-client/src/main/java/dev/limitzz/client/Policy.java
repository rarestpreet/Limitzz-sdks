package dev.limitzz.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.Map;

/** A policy (see the server's PolicyResponse schema). Unknown fields are ignored. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Policy(String id, String projectId, String name, String endpoint, String algorithmType,
                     Map<String, Object> algorithmConfig, Map<String, Object> keyStrategy, String failMode, String status,
                     String sensitiveCategory, String createdBy, String createdVia, String createdAt, String updatedAt) {

    /** This policy's settings as a template (for comparison or copying). */
    public PolicyTemplate template() {
        return new PolicyTemplate(algorithmType, algorithmConfig, keyStrategy, failMode);
    }
}
