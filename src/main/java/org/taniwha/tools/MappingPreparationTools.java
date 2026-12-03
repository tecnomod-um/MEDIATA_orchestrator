package org.taniwha.tools;

import org.springframework.stereotype.Component;
import org.taniwha.dto.ColumnInFileDTO;
import org.taniwha.dto.MappingSuggestRequestDTO;
import org.taniwha.dto.MappingSuggestResponseDTO;
import org.taniwha.tools.dto.MappingPreparationContracts.*;
import org.taniwha.tools.dto.NodeToolContracts.Datasets;
import java.util.*;

@Component
public class MappingPreparationTools implements ToolProvider {
    private final NodeDatasetTools datasets;
    private final MappingTools mappings;
    public MappingPreparationTools(NodeDatasetTools datasets, MappingTools mappings) {
        this.datasets = datasets; this.mappings = mappings;
    }

    @ToolOperation(name="mappings.draft_from_datasets", effect=ToolOperation.Effect.COMPUTE,
            permission=ToolOperation.Permission.NODE_ACCESS,
            description="Fetch approved variable/domain metadata for up to ten datasets at one node and draft mappings to an explicit target schema. Returns the released sourceColumns alongside the hierarchy so a user can review and load the draft. Optional terminology annotations are preserved. Never applies or saves mappings; at most 250 variables and 500 domain values per variable.")
    public MappingSuggestResponseDTO draft(ToolCallContext context, Draft request) {
        var metadata = datasets.elements(context, new Datasets(request.node(), request.fileNames()));
        if (metadata == null || !metadata.isArray() || metadata.size() != request.fileNames().size()) throw invalid();
        var columns = new LinkedHashMap<List<String>, ColumnInFileDTO>();
        var seenFiles = new HashSet<String>();
        for (var file : metadata) {
            String name = file.path("fileName").asText();
            if (!file.path("fileName").isTextual() || !request.fileNames().contains(name) || !seenFiles.add(name) || !file.path("elements").isArray()) throw invalid();
            for (var element : file.path("elements")) {
                String nameOfColumn = element.path("column").asText();
                if (!element.path("column").isTextual() || nameOfColumn.isBlank() || nameOfColumn.length() > 500 || !element.path("values").isArray()
                        || element.path("values").size() > 500 || columns.size() >= 250) throw invalid();
                var values = new ArrayList<String>();
                for (var value : element.path("values")) {
                    if (!value.isTextual() || value.asText().length() > 2048) throw invalid();
                    values.add(value.asText());
                }
                var column = new ColumnInFileDTO();
                column.setNodeId(request.node().nodeId()); column.setFileName(name);
                column.setColumn(nameOfColumn); column.setValues(List.copyOf(values));
                if (columns.putIfAbsent(List.of(name, nameOfColumn), column) != null) throw invalid();
            }
        }
        if (columns.isEmpty()) throw new IllegalArgumentException("No released variables are available for drafting");
        var annotated = new HashSet<List<String>>();
        for (var annotation : request.annotations()) {
            var key = List.of(annotation.fileName(), annotation.column());
            var column = columns.get(key);
            if (column == null || !annotated.add(key) || !column.getValues().containsAll(annotation.valueTerminologies().keySet()))
                throw new IllegalArgumentException("Annotations must refer to an extracted variable and its released values");
            column.setTerminology(annotation.terminology());
            column.setValueTerminologies(annotation.valueTerminologies());
        }
        var input = new MappingSuggestRequestDTO();
        input.setElementFiles(List.copyOf(columns.values())); input.setSchema(request.targetSchema().toString());
        var result=mappings.suggest(context.authentication(), input);
        return new MappingSuggestResponseDTO(result.isSuccess(),result.getMessage(),result.getHierarchy(),input.getElementFiles());
    }

    private static ToolException invalid() {
        return new ToolException(ToolError.Code.INVALID_DEPENDENCY_RESPONSE,
                "Node variable metadata is invalid or exceeds draft limits", ToolError.Retry.NEVER, ToolError.Outcome.NOT_STARTED);
    }
}
