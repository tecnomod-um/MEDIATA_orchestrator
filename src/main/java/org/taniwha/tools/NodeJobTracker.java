package org.taniwha.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.taniwha.tools.dto.NodeToolContracts.*;
import org.taniwha.tools.state.ToolJobStore;

import java.time.Instant;
import java.util.Map;
import java.util.function.Supplier;

/** Durable ownership and results for tool-created jobs; manual job handling is unchanged. */
@Component
public class NodeJobTracker {
    private final ObjectMapper json;
    private final NodeToolClient client;
    private final ToolJobStore store;

    public NodeJobTracker(ObjectMapper json, NodeToolClient client, ToolJobStore store) {
        this.json = json; this.client = client; this.store = store;
    }

    ProcessingResult start(ToolCallContext context, Node node, JobKind kind, Supplier<NodeToolClient.Reply> action) {
        client.requireAccess(context, node);
        JsonNode result = action.get().json(json);
        String jobId = result.isObject() ? result.path("jobId").asText("") : "";
        if (jobId.isBlank()) return new ProcessingResult(false, null, result);
        org.taniwha.tools.dto.NodeToolContracts.identifier(jobId);
        store.remember(context.authentication().getName(), node.nodeId(), kind, jobId);
        return new ProcessingResult(true, jobId, null);
    }

    JobStatus status(ToolCallContext context, JobQuery query) {
        var job = owned(context, query);
        if (job.resultState() == ToolJobStore.ResultState.COMPLETE) return new JobStatus(query.jobId(), "DONE", 100, "", "Result retained");
        return fetchStatus(context, query);
    }

    JobResult result(ToolCallContext context, JobQuery query) {
        var job = owned(context, query);
        if (job.resultState() == ToolJobStore.ResultState.COMPLETE) return retained(job);
        checkFetchState(job);
        JobStatus status = fetchStatus(context, query);
        if (!"DONE".equals(status.state())) return new JobResult(query.jobId(), status.state(), null);
        if (!store.claimResult(job)) {
            var current = owned(context, query);
            if (current.resultState() == ToolJobStore.ResultState.COMPLETE) return retained(current);
            checkFetchState(current);
            throw pending();
        }
        try {
            var reply = client.request(context, query.node(), HttpMethod.GET, prefix(query.kind()) + "/result/" + query.jobId(),
                    Map.of(), null, true, MediaType.ALL);
            JsonNode result = query.kind() == JobKind.HARMONIZATION ? json.getNodeFactory().textNode(reply.text()) : reply.json(json);
            store.completeResult(job, json.writeValueAsString(result));
            return new JobResult(query.jobId(), "DONE", result);
        } catch (Exception failure) {
            try { store.uncertainResult(job); } catch (RuntimeException unavailable) { /* FETCHING remains a durable fence. */ }
            throw unknown();
        }
    }

    JobStatus cancel(ToolCallContext context, JobQuery query) {
        var job = owned(context, query);
        if (query.kind() != JobKind.DISCOVERY) throw new IllegalArgumentException("Only discovery jobs support cancellation");
        if (job.resultState() != ToolJobStore.ResultState.NONE) throw new ToolException(ToolError.Code.CONFLICT,
                "A result retrieval has already started or completed", ToolError.Retry.NEVER, ToolError.Outcome.COMPLETED);
        JsonNode result = client.request(context, query.node(), HttpMethod.POST, prefix(query.kind()) + "/cancel/" + query.jobId(),
                Map.of(), null, true, MediaType.APPLICATION_JSON).json(json);
        return new JobStatus(query.jobId(), result.path("state").asText("UNKNOWN"), result.path("percent").asInt(),
                result.path("currentFile").asText(""), result.path("message").asText(""));
    }

    private JobStatus fetchStatus(ToolCallContext context, JobQuery query) {
        try {
            JsonNode data = client.request(context, query.node(), HttpMethod.GET, prefix(query.kind()) + "/status/" + query.jobId(),
                    Map.of(), null, true, MediaType.APPLICATION_JSON).json(json);
            return new JobStatus(query.jobId(), data.path("state").asText("UNKNOWN"), data.path("percent").asInt(),
                    data.path("currentFile").asText(""), data.path("message").asText(""));
        } catch (NodeToolClient.NodeToolException failure) {
            if (failure.status() == 404 || failure.status() == 410) throw new ToolException(ToolError.Code.RESULT_UNAVAILABLE,
                    "The node no longer retains this job; do not resubmit it automatically",
                    ToolError.Retry.RECONCILE_FIRST, ToolError.Outcome.UNKNOWN);
            throw failure;
        }
    }

    private ToolJobStore.Job owned(ToolCallContext context, JobQuery query) {
        if (query == null) throw new IllegalArgumentException("Job query is required");
        client.requireAccess(context, query.node());
        var job = store.find(context.authentication().getName(), query.node().nodeId(), query.kind(), query.jobId());
        if (job == null) throw new AccessDeniedException("Only this caller's retained tool-created jobs are accessible");
        return job;
    }

    private JobResult retained(ToolJobStore.Job job) {
        try { return new JobResult(job.jobId(), "DONE", json.readTree(job.resultJson())); }
        catch (Exception invalid) { throw unknown(); }
    }

    private static void checkFetchState(ToolJobStore.Job job) {
        if (job.resultState() == ToolJobStore.ResultState.UNKNOWN) throw unknown();
        if (job.resultState() == ToolJobStore.ResultState.FETCHING) {
            if (job.fetchingSince() == null || job.fetchingSince().plusSeconds(600).isBefore(Instant.now())) throw unknown();
            throw pending();
        }
    }

    private static ToolException pending() {
        return new ToolException(ToolError.Code.IN_PROGRESS, "Another caller request is retrieving this result",
                ToolError.Retry.SAME_INVOCATION, ToolError.Outcome.IN_PROGRESS);
    }
    private static ToolException unknown() {
        return new ToolException(ToolError.Code.OUTCOME_UNKNOWN, "Result retrieval may have consumed the node result; reconciliation is required",
                ToolError.Retry.RECONCILE_FIRST, ToolError.Outcome.UNKNOWN);
    }
    private static String prefix(JobKind kind) {
        return switch (kind) {
            case DISCOVERY -> "/api/data/processList";
            case CLEANING -> "/api/files/clean";
            case HARMONIZATION -> "/api/harmonization/parse";
        };
    }
}
