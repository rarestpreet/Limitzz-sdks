package dev.limitzz.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** A project (see the server's ProjectResponse schema). Unknown fields are ignored. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Project(String id, String customerId, String name, String status, int policyCount, String createdBy,
                      String createdVia, String createdAt, String updatedAt) {
}
