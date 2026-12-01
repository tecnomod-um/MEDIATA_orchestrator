package org.taniwha.tools.dto;

public final class TerminologyToolRequests {
    private TerminologyToolRequests() { }

    public record Search(@jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(min=1,max=500) String query) {
        public Search {
            if (query == null || query.isBlank() || query.length() > 500) {
                throw new IllegalArgumentException("Query must contain 1 to 500 characters");
            }
            query = query.trim();
        }
    }

    public record ClassFields(@jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Pattern(regexp="[A-Za-z][A-Za-z0-9_]{0,127}") String type) {
        public ClassFields {
            if (type == null || !type.matches("[A-Za-z][A-Za-z0-9_]{0,127}")) {
                throw new IllegalArgumentException("A class type identifier is required");
            }
        }
    }
}
