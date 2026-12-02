package org.taniwha.tools.dto;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.Map;
import static org.taniwha.tools.dto.NodeToolContracts.*;

public final class MappingPreparationContracts {
    private MappingPreparationContracts() { }

    public record Annotation(@NotBlank String fileName, @NotBlank @Size(max=500) String column,
                             @Size(max=2000) String terminology,
                             @Size(max=500) Map<@Size(max=2048) String, @Size(max=2000) String> valueTerminologies) {
        public Annotation {
            fileName = NodeToolContracts.fileName(fileName);
            valueTerminologies = valueTerminologies == null ? Map.of() : Map.copyOf(valueTerminologies);
        }
    }

    public record Draft(@NotNull @Valid Node node,
                        @NotEmpty @Size(max=10) List<@NotBlank String> fileNames,
                        @NotNull JsonNode targetSchema,
                        @Size(max=250) List<@Valid Annotation> annotations) implements NodeScope.Single {
        public Draft {
            if (node == null || fileNames == null || fileNames.isEmpty() || fileNames.size() > 10)
                throw new IllegalArgumentException("Select one to ten datasets at one node");
            fileNames = fileNames.stream().map(NodeToolContracts::fileName).distinct().toList();
            if (targetSchema == null || !targetSchema.isObject()) throw new IllegalArgumentException("An explicit target schema object is required");
            targetSchema = targetSchema.deepCopy();
            annotations = annotations == null ? List.of() : List.copyOf(annotations);
        }
        public JsonNode targetSchema() { return targetSchema.deepCopy(); }
    }
}
