package org.taniwha.tools.dto;

import org.taniwha.model.ProjectProvenanceRecord;

import java.util.List;
import java.util.Map;

public final class ProvenanceToolContracts {
    private ProvenanceToolContracts() { }

    public record ProjectQuery(@jakarta.validation.constraints.NotBlank String projectId) {
        public ProjectQuery {
            projectId = required(projectId, "Project ID");
        }
    }

    public record ActivityQuery(@jakarta.validation.constraints.NotBlank String projectId,
                                @jakarta.validation.constraints.Min(0) int page,
                                @jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(100) int size) {
        public ActivityQuery {
            projectId = required(projectId, "Project ID");
            if (page < 0 || size < 1 || size > 100) {
                throw new IllegalArgumentException("Page must be non-negative and size between 1 and 100");
            }
        }
    }

    public record EventQuery(@jakarta.validation.constraints.NotBlank String projectId, @jakarta.validation.constraints.NotBlank String eventId) {
        public EventQuery {
            projectId = required(projectId, "Project ID");
            eventId = required(eventId, "Event ID");
        }
    }

    public record ActivityPage(List<ProjectProvenanceRecord> events, int page, int size,
                               long totalElements, int totalPages) {
        public ActivityPage { events = List.copyOf(events); }
    }

    public record ProvDocument(Map<String, Object> document) { }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value.trim();
    }
}
