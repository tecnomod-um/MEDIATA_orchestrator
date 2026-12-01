package org.taniwha.agents;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.taniwha.dto.SystemCapabilitiesDTO;
import org.taniwha.tools.ToolError;
import org.taniwha.tools.dto.DiscoveryToolContracts;
import org.taniwha.tools.dto.NodeToolContracts;

import java.time.Instant;
import java.util.List;

public final class AgentContracts {
    private AgentContracts() { }

    public record InspectionRequest(
            @Size(max = 128) @Schema(description = "Optional project scope", maxLength = 128) String projectId,
            @Min(1) @Max(3) @Schema(defaultValue = "1", minimum = "1", maximum = "3") Integer maxNodes) {
        public InspectionRequest {
            projectId = projectId == null || projectId.isBlank() ? null : projectId.trim();
            if (projectId != null && projectId.length() > 128) {
                throw new IllegalArgumentException("projectId must not exceed 128 characters");
            }
            maxNodes = maxNodes == null ? 1 : maxNodes;
            if (maxNodes < 1 || maxNodes > 3) {
                throw new IllegalArgumentException("maxNodes must be between 1 and 3");
            }
        }
    }

    public enum RunState { COMPLETED, PARTIAL }

    public record InspectionReport(String conversationId, RunState state,
                                   SystemCapabilitiesDTO capabilities,
                                   List<DiscoveryToolContracts.ProjectSummary> projects,
                                   List<NodeCheck> nodes, List<StepFailure> failures,
                                   List<MessageTrace> messages) {
        public InspectionReport {
            projects = List.copyOf(projects);
            nodes = List.copyOf(nodes);
            failures = List.copyOf(failures);
            messages = List.copyOf(messages);
        }
    }

    public record NodeCheck(String nodeId, String name, boolean metadataAvailable, boolean fdpAvailable) { }

    public record StepFailure(String operation, String nodeId, ToolError error) { }

    public record MessageTrace(String sender, String receiver, String performative,
                               String conversationId, String replyWith, String inReplyTo,
                               String operation, Instant timestamp) { }

    public record ToolReply(JsonNode data, ToolError error) { }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "tool")
    @JsonSubTypes({
            @JsonSubTypes.Type(value = Capabilities.class, name = "system.capabilities"),
            @JsonSubTypes.Type(value = Projects.class, name = "projects.list"),
            @JsonSubTypes.Type(value = ListNodes.class, name = "nodes.list"),
            @JsonSubTypes.Type(value = Metadata.class, name = "nodes.metadata"),
            @JsonSubTypes.Type(value = Fdp.class, name = "nodes.fdp_metadata"),
            @JsonSubTypes.Type(value = SummaryProfile.class, name = "datasets.profile"),
            @JsonSubTypes.Type(value = SummaryFilter.class, name = "datasets.filter")
    })
    public sealed interface Command permits Capabilities, Projects, ListNodes, Metadata, Fdp, SummaryProfile, SummaryFilter {
        @JsonIgnore
        String toolName();
    }

    public record SummaryProfile(@NotNull @Valid NodeToolContracts.Datasets request) implements Command {
        public SummaryProfile { if (request == null) throw new IllegalArgumentException("Dataset request required"); }
        @Override @JsonIgnore public String toolName() { return "datasets.profile"; }
    }

    public record SummaryFilter(@NotNull @Valid NodeToolContracts.FilterDatasets request) implements Command {
        public SummaryFilter { if (request == null) throw new IllegalArgumentException("Filter request required"); }
        @Override @JsonIgnore public String toolName() { return "datasets.filter"; }
    }

    public record Capabilities() implements Command {
        @Override
        @JsonIgnore
        public String toolName() { return "system.capabilities"; }
    }

    public record Projects() implements Command {
        @Override
        @JsonIgnore
        public String toolName() { return "projects.list"; }
    }

    public record ListNodes(@NotNull @Valid DiscoveryToolContracts.NodeQuery query) implements Command {
        public ListNodes {
            if (query == null) throw new IllegalArgumentException("Node query is required");
        }

        @Override
        @JsonIgnore
        public String toolName() { return "nodes.list"; }
    }

    public record Metadata(@NotNull @Valid NodeToolContracts.Node node) implements Command {
        public Metadata {
            if (node == null) throw new IllegalArgumentException("Node is required");
        }

        @Override
        @JsonIgnore
        public String toolName() { return "nodes.metadata"; }
    }

    public record Fdp(@NotNull @Valid NodeToolContracts.FdpQuery query) implements Command {
        public Fdp {
            if (query == null) throw new IllegalArgumentException("FDP query is required");
        }

        @Override
        @JsonIgnore
        public String toolName() { return "nodes.fdp_metadata"; }
    }
}
