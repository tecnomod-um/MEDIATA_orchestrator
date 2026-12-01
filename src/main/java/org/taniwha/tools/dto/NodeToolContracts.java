package org.taniwha.tools.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import io.swagger.v3.oas.annotations.media.Schema;
import org.taniwha.tools.dto.ProcessingToolContracts.CleaningOptions;
import org.taniwha.tools.dto.ProcessingToolContracts.MappingSpec;
import org.taniwha.tools.dto.FilterToolContracts.FilterDocument;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

public final class NodeToolContracts {
    private NodeToolContracts() { }

    public record Node(@Schema(requiredMode=Schema.RequiredMode.REQUIRED, minLength=1) String nodeId,
                       @Schema(description="Optional project scope. The node must belong to this project when supplied.") String projectId) implements NodeScope {
        public List<Node> scopedNodes() { return List.of(this); }
        public Node {
            nodeId = required(nodeId, "Node ID");
            projectId = projectId == null || projectId.isBlank() ? null : projectId.trim();
        }
    }

    public enum Category { DATASETS, MAPPED_DATASETS, FHIR_MAPPINGS, DATASET_ELEMENTS, DATASET_METADATA }
    public enum FdpResource {
        ROOT, CATALOGS, CATALOG, DATASETS, DATASET, DISTRIBUTIONS, DISTRIBUTION,
        PROFILE, METADATA_SCHEMA, SPEC, CATALOG_SPEC, DATASET_SPEC, DISTRIBUTION_SPEC, SHAPE, ACCESS, MAPPING_SPEC
    }

    public record FdpQuery(@NotNull @Valid Node node, @NotNull FdpResource resource, String resourceId) implements NodeScope.Single {
        public FdpQuery {
            if (node == null || resource == null) throw new IllegalArgumentException("Node and resource are required");
            if (resource != FdpResource.ROOT && resource != FdpResource.CATALOGS && resource != FdpResource.SPEC) {
                resourceId = identifier(resourceId);
            } else if (resourceId != null) {
                throw new IllegalArgumentException("This resource does not accept an ID");
            }
        }
    }

    public record MetadataDocument(String mediaType, String content) { }
    public record FilesQuery(@NotNull @Valid Node node, @NotNull Category category) implements NodeScope.Single {
        public FilesQuery { requireNode(node); if (category == null) throw new IllegalArgumentException("Category is required"); }
    }
    public record FileInfo(String name, long sizeBytes, long createdAtMs, long lastModifiedAtMs) { }
    public record FileQuery(@NotNull @Valid Node node, @NotNull Category category, @NotBlank String name) implements NodeScope.Single {
        public FileQuery { requireNode(node); if (category == null) throw new IllegalArgumentException("Category is required"); name = fileName(name); }
    }
    public record RenameFile(@NotNull @Valid Node node, @NotNull Category category, @NotBlank String from, @NotBlank String to) implements NodeScope.Single {
        public RenameFile { requireNode(node); if (category == null) throw new IllegalArgumentException("Category is required"); from = fileName(from); to = fileName(to); }
    }
    public record ElementDocument(@NotNull @Valid Node node, @NotBlank String fileName, @NotNull @Size(max=2000000) String csvData) implements NodeScope.Single {
        public ElementDocument {
            requireNode(node); fileName = NodeToolContracts.fileName(fileName);
            if (csvData == null || csvData.length() > 2_000_000) throw new IllegalArgumentException("Element metadata is required and limited to 2 MB");
        }
    }
    public record Datasets(@NotNull @Valid Node node, @NotEmpty @Size(min=1,max=100) List<@NotBlank String> fileNames) implements NodeScope.Single {
        public Datasets {
            requireNode(node);
            if (fileNames == null || fileNames.isEmpty() || fileNames.size() > 100) throw new IllegalArgumentException("Supply 1 to 100 datasets");
            fileNames = fileNames.stream().map(NodeToolContracts::fileName).distinct().toList();
        }
    }
    public enum FeatureOverride { continuous, categorical }
    public record DatasetFilter(@Schema(requiredMode=Schema.RequiredMode.REQUIRED) String fileName,
                                @jakarta.validation.Valid FilterDocument filters, Map<String, FeatureOverride> featureTypes) {
        public DatasetFilter {
            fileName = NodeToolContracts.fileName(fileName);
            featureTypes = featureTypes == null ? Map.of() : Map.copyOf(featureTypes);
        }
        public Map<String,Object> wire() { return Map.of("fileName",fileName,"filters",filters==null?Map.of():filters.wire(),"featureTypes",featureTypes); }
    }
    public record FilterDatasets(@NotNull @Valid Node node, @NotEmpty @Valid @Size(min=1,max=100) List<@Valid DatasetFilter> multipleFileFilters) implements NodeScope.Single {
        public FilterDatasets {
            requireNode(node);
            if (multipleFileFilters == null || multipleFileFilters.isEmpty() || multipleFileFilters.size() > 100) throw new IllegalArgumentException("Supply 1 to 100 dataset filters");
            multipleFileFilters = List.copyOf(multipleFileFilters);
        }
    }
    // Schema-driven mapping and cleaning configuration are JSON documents validated by the node.
    public record Cleaning(@Schema(requiredMode=Schema.RequiredMode.REQUIRED) Node node,
                           @Schema(requiredMode=Schema.RequiredMode.REQUIRED) Category category,
                           @Schema(requiredMode=Schema.RequiredMode.REQUIRED) String name, @jakarta.validation.Valid CleaningOptions options) implements NodeScope.Single {
        public Cleaning { requireNode(node); if (category == null) throw new IllegalArgumentException("Category is required"); name = fileName(name); if(options!=null) options.validate(); }
    }
    public record Normalization(@NotNull @Valid Node node, @NotNull Category category, @NotBlank String name, @Size(max=10000) List<@NotBlank String> columns, @jakarta.validation.Valid CleaningOptions cleaningOptions) implements NodeScope.Single {
        public Normalization { requireNode(node); if (category == null) throw new IllegalArgumentException("Category is required"); name = fileName(name); columns = columns == null ? List.of() : List.copyOf(columns); if(cleaningOptions!=null) cleaningOptions.validate(); }
    }
    public record Harmonization(@Schema(requiredMode=Schema.RequiredMode.REQUIRED) Node node,
                                @Schema(requiredMode=Schema.RequiredMode.REQUIRED,description="Mapping configuration filename to node-local dataset filenames") Map<String, List<String>> fileMappings,
                                @Schema(requiredMode=Schema.RequiredMode.REQUIRED) @jakarta.validation.Valid MappingSpec mappingSpec, @jakarta.validation.Valid CleaningOptions cleaningOptions) implements NodeScope.Single {
        public Harmonization {
            requireNode(node);
            if(mappingSpec==null) throw new IllegalArgumentException("Mapping specification is required");
            mappingSpec.validate();
            if(cleaningOptions!=null) cleaningOptions.validate();
            if (fileMappings == null || fileMappings.isEmpty() || fileMappings.size() > 100) throw new IllegalArgumentException("File mappings are required");
            var safe = new java.util.LinkedHashMap<String, List<String>>();
            fileMappings.forEach((name, sources) -> safe.put(fileName(name), sources.stream().map(NodeToolContracts::fileName).toList()));
            fileMappings = Map.copyOf(safe);
        }
    }
    public record SemanticProcess(@NotNull @Valid Node node, @NotBlank String datasetFileName, @NotBlank String semanticCdePath, @NotEmpty @Size(min=1,max=100) List<@NotBlank String> mappingIds, String outputFileName) implements NodeScope.Single {
        public SemanticProcess {
            requireNode(node); datasetFileName = fileName(datasetFileName);
            semanticCdePath = required(semanticCdePath, "Semantic CDE path");
            if (semanticCdePath.contains("..") || semanticCdePath.contains(":") || semanticCdePath.startsWith("/") || semanticCdePath.contains("\\") || semanticCdePath.contains("%")) throw new IllegalArgumentException("A registry-relative path is required");
            if (mappingIds == null || mappingIds.isEmpty() || mappingIds.size() > 100) throw new IllegalArgumentException("Mapping IDs are required");
            mappingIds = mappingIds.stream().map(NodeToolContracts::identifier).toList();
            if (outputFileName != null) outputFileName = fileName(outputFileName);
        }
    }
    public enum JobKind { DISCOVERY, CLEANING, HARMONIZATION }
    public record JobQuery(@NotNull @Valid Node node, @NotNull JobKind kind, @NotBlank String jobId) implements NodeScope.Single {
        public JobQuery { requireNode(node); if (kind == null) throw new IllegalArgumentException("Job kind is required"); jobId = identifier(jobId); }
    }
    public record ProcessingResult(boolean accepted, String jobId, JsonNode result) { }
    public record Pooling(@NotNull @Valid Node node, @NotNull @Valid DatasetFilter dataset) implements NodeScope.Single {
        public Pooling { requireNode(node); if (dataset == null) throw new IllegalArgumentException("Dataset is required"); }
    }
    public record Shareability(@NotNull @Valid Node node, @NotBlank String fileName, boolean downloadable) implements NodeScope.Single {
        public Shareability { requireNode(node); fileName = NodeToolContracts.fileName(fileName); }
    }
    public record JobStatus(String jobId, String state, int percent, String currentFile, String message) { }
    public record JobResult(String jobId, String state, JsonNode result) { }
    public record OperationResult(boolean completed, String message) { }
    public record FileChange(boolean completed, String fileName) { }

    public static String fileName(String name) {
        name = required(name, "File name");
        if (name.length() > 255 || name.equals(".") || name.equals("..") || name.matches(".*[/\\\\%?#:{}\\p{Cntrl}].*")) throw new IllegalArgumentException("A plain file name is required");
        return name;
    }
    public static String identifier(String value) {
        value = required(value, "Resource ID");
        if (!value.matches("[A-Za-z0-9_-][A-Za-z0-9_.-]{0,199}") || value.contains("..")) throw new IllegalArgumentException("Invalid resource ID");
        return value;
    }
    private static String required(String value, String label) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(label + " is required");
        return value.trim();
    }
    private static void requireNode(Node node) { if (node == null) throw new IllegalArgumentException("Node is required"); }
    private static void requireObject(JsonNode value, boolean required) {
        if ((value == null && required) || (value != null && !value.isObject())) throw new IllegalArgumentException("A JSON object is required");
    }
}
