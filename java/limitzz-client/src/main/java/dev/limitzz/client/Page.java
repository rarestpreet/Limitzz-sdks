package dev.limitzz.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/** One page of a list (see the server's PageResponse schema). */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Page<T>(List<T> content, int pageNumber, int pageSize, long totalElements, int totalPages, boolean hasNext) {
}
