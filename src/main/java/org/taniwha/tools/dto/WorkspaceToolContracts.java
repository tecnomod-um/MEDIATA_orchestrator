package org.taniwha.tools.dto;

import com.fasterxml.jackson.databind.JsonNode;

public final class WorkspaceToolContracts {
    private WorkspaceToolContracts() { }
    public record SchemaDocument(@jakarta.validation.constraints.NotNull @io.swagger.v3.oas.annotations.media.Schema(type="object",description="JSON Schema document. Its schema keywords and nested values are intentionally open.",additionalProperties=io.swagger.v3.oas.annotations.media.Schema.AdditionalPropertiesValue.TRUE) JsonNode schema) {
        public SchemaDocument {
            if (schema == null || !schema.isObject()) throw new IllegalArgumentException("A schema object is required");
        }
    }
    public record MappingDocument(@jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max=2000000) String csv) {
        public MappingDocument {
            if (csv == null || csv.isBlank() || csv.length() > 2_000_000) throw new IllegalArgumentException("A mapping CSV of at most 2 MB is required");
        }
    }
}
