package org.taniwha.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.taniwha.tools.dto.NodeToolContracts.*;

import java.util.Map;

@Component
public class NodeDatasetTools implements ToolProvider {
    private final NodeToolClient client;
    private final NodeJobTracker jobs;
    private final ObjectMapper json;
    public NodeDatasetTools(NodeToolClient client, NodeJobTracker jobs, ObjectMapper json) {
        this.client = client; this.jobs = jobs; this.json = json;
    }

    @ToolOperation(name = "datasets.profile", description = "Run node-side disclosure-controlled statistics, returning released aggregates or a tool-owned job ID; never transfers rows.", effect = ToolOperation.Effect.START_PROCESSING, permission = ToolOperation.Permission.NODE_ACCESS, execution = ToolOperation.Execution.OPTIONAL_JOB, cancellationSupported = true)
    public ProcessingResult profile(ToolCallContext context, Datasets request) {
        approve(context, request.node(), "datasets.profile", request);
        return jobs.start(context, request.node(), JobKind.DISCOVERY, () -> post(context, request.node(), "/api/data/processList", Map.of("fileNames", request.fileNames())));
    }

    @ToolOperation(name = "datasets.filter", description = "Run disclosure-controlled filtered discovery at the node; preserves node suppression policy.", effect = ToolOperation.Effect.START_PROCESSING, permission = ToolOperation.Permission.NODE_ACCESS, execution = ToolOperation.Execution.OPTIONAL_JOB, cancellationSupported = true)
    public ProcessingResult filter(ToolCallContext context, FilterDatasets request) {
        approve(context, request.node(), "datasets.filter", request);
        return jobs.start(context, request.node(), JobKind.DISCOVERY, () -> post(context, request.node(), "/api/data/filterByNameList", Map.of("multipleFileFilters", request.multipleFileFilters().stream().map(DatasetFilter::wire).toList())));
    }

    @ToolOperation(name = "datasets.extract_elements", description = "Extract node-approved variable/domain metadata, not patient rows.", effect = ToolOperation.Effect.COMPUTE, permission = ToolOperation.Permission.NODE_ACCESS)
    public JsonNode elements(ToolCallContext context, Datasets request) {
        return post(context, request.node(), "/api/data/extractElements", Map.of("fileNames", request.fileNames())).json(json);
    }

    @ToolOperation(name = "cleaning.validate", description = "Validate cleaning options on a stored node file without applying them.", effect = ToolOperation.Effect.COMPUTE, permission = ToolOperation.Permission.NODE_ACCESS)
    public JsonNode validateCleaning(ToolCallContext context, Cleaning request) {
        return clean(context, request, "/validate").json(json);
    }

    @ToolOperation(name = "cleaning.normalization_stats", description = "Calculate normalization bounds at the node for explicitly selected columns.", effect = ToolOperation.Effect.COMPUTE, permission = ToolOperation.Permission.NODE_ACCESS)
    public JsonNode normalization(ToolCallContext context, Normalization request) {
        var body = json.createObjectNode(); body.set("columns", json.valueToTree(request.columns()));
        if (request.cleaningOptions() != null) body.set("cleaningOptions", json.valueToTree(request.cleaningOptions()));
        JsonNode response = client.request(context, request.node(), HttpMethod.POST, "/api/files/clean/normalization-stats",
                Map.of("category", request.category().name(), "name", request.name()), body, true, MediaType.APPLICATION_JSON).json(json);
        if (!response.path("columns").isObject()) throw new NodeToolClient.NodeToolException(502, "Invalid normalization statistics");
        var released = json.createObjectNode();
        // Legacy node normalization endpoints do not apply Discovery's small-cohort suppression.
        response.path("columns").fields().forEachRemaining(column -> {
            JsonNode statistics = column.getValue();
            if (statistics.path("validCount").asLong(0) <= 5) {
                released.set(column.getKey(), json.createObjectNode().put("suppressed", true));
            } else {
                var safe = json.createObjectNode();
                for (String field : java.util.List.of("present", "min", "max", "validCount")) {
                    safe.set(field, statistics.path(field).deepCopy());
                }
                released.set(column.getKey(), safe);
            }
        });
        return json.createObjectNode().set("columns", released);
    }

    @ToolOperation(name = "cleaning.start", description = "Start cleaning a file in place at its node; requires explicit host approval.", effect = ToolOperation.Effect.START_PROCESSING, permission = ToolOperation.Permission.NODE_ACCESS, execution = ToolOperation.Execution.OPTIONAL_JOB)
    public ProcessingResult startCleaning(ToolCallContext context, Cleaning request) {
        approve(context, request.node(), "cleaning.start", request);
        return jobs.start(context, request.node(), JobKind.CLEANING, () -> clean(context, request, "/start"));
    }

    @ToolOperation(name = "harmonization.start", description = "Apply an explicit mapping specification and optional cleaning at the node; requires host approval.", effect = ToolOperation.Effect.START_PROCESSING, permission = ToolOperation.Permission.NODE_ACCESS, execution = ToolOperation.Execution.OPTIONAL_JOB)
    public ProcessingResult harmonize(ToolCallContext context, Harmonization request) {
        approve(context, request.node(), "harmonization.start", request);
        var body = json.createObjectNode(); body.set("fileMappings", json.valueToTree(request.fileMappings()));
        body.set("mappingSpec", json.valueToTree(request.mappingSpec()));
        if (request.cleaningOptions() != null) body.set("cleaningOptions", json.valueToTree(request.cleaningOptions()));
        return jobs.start(context, request.node(), JobKind.HARMONIZATION, () -> post(context, request.node(), "/api/harmonization/parse", body));
    }

    @ToolOperation(name = "semantic_cde.registry_matches", description = "Find executable registry matches using a node dataset's shape without transferring its rows.", effect = ToolOperation.Effect.COMPUTE, permission = ToolOperation.Permission.NODE_ACCESS)
    public JsonNode registryMatches(ToolCallContext context, FileQuery request) {
        requireDataset(request);
        return client.request(context, request.node(), HttpMethod.GET, "/api/semantic-cde/datasets/" + request.name() + "/registry-matches",
                Map.of(), null, true, MediaType.APPLICATION_JSON).json(json);
    }

    @ToolOperation(name = "semantic_cde.process", description = "Execute explicitly selected Semantic-CDE mappings on a node dataset; requires host approval.", effect = ToolOperation.Effect.START_PROCESSING, permission = ToolOperation.Permission.NODE_ACCESS)
    public JsonNode processSemantic(ToolCallContext context, SemanticProcess request) {
        approve(context, request.node(), "semantic_cde.process", request);
        var body = json.createObjectNode(); body.put("datasetFileName", request.datasetFileName());
        body.put("semanticCdePath", request.semanticCdePath()); body.set("mappingIds", json.valueToTree(request.mappingIds()));
        if (request.outputFileName() != null) body.put("outputFileName", request.outputFileName());
        return post(context, request.node(), "/api/semantic-cde/process", body).json(json);
    }

    @ToolOperation(name = "node_jobs.status", description = "Read the status of this caller's tool-created discovery, cleaning or harmonization job.", permission = ToolOperation.Permission.NODE_ACCESS)
    public JobStatus status(ToolCallContext context, JobQuery request) { return jobs.status(context, request); }

    @ToolOperation(name = "node_jobs.result", description = "Retrieve this caller's tool-created job results, retained for 24 hours. Unknown consuming-read outcomes require reconciliation; manual jobs are not consumed.", permission = ToolOperation.Permission.NODE_ACCESS)
    public JobResult result(ToolCallContext context, JobQuery request) { return jobs.result(context, request); }

    @ToolOperation(name = "node_jobs.cancel", description = "Cancel this caller's tool-created discovery job; requires host approval.", effect = ToolOperation.Effect.WRITE, permission = ToolOperation.Permission.NODE_ACCESS)
    public JobStatus cancel(ToolCallContext context, JobQuery request) {
        approve(context, request.node(), "node_jobs.cancel", request); return jobs.cancel(context, request);
    }

    @ToolOperation(name = "datasets.approximate_pool", description = "Request the node's privacy-preserving pooling release; may spend privacy budget and requires host approval.", effect = ToolOperation.Effect.START_PROCESSING, permission = ToolOperation.Permission.NODE_ACCESS)
    public JsonNode approximatePool(ToolCallContext context, Pooling request) {
        approve(context, request.node(), "datasets.approximate_pool", request);
        return post(context, request.node(), "/api/data/approximatePool", request.dataset().wire()).json(json);
    }

    private NodeToolClient.Reply clean(ToolCallContext context, Cleaning request, String suffix) {
        return client.request(context, request.node(), HttpMethod.POST, "/api/files/clean" + suffix,
                Map.of("category", request.category().name(), "name", request.name()), request.options(), true, MediaType.APPLICATION_JSON);
    }
    private NodeToolClient.Reply post(ToolCallContext context, Node node, String path, Object body) {
        return client.request(context, node, HttpMethod.POST, path, Map.of(), body, true, MediaType.APPLICATION_JSON);
    }
    private void approve(ToolCallContext context, Node node, String operation, Object input) {
        client.requireAccess(context, node); context.requireApproval(operation, input);
    }
    private static void requireDataset(FileQuery request) {
        if (request.category() != Category.DATASETS) throw new IllegalArgumentException("A dataset reference is required");
    }
}
