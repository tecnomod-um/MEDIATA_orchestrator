package org.taniwha.agents.platform;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.taniwha.tools.ToolCallContext;
import org.taniwha.tools.dto.NodeToolContracts;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

public final class PlatformContracts {
    public static final int MAX_INPUT_BYTES = 1024 * 1024;
    public static final int MAX_RESULT_BYTES = 2 * 1024 * 1024;
    public static final int MAX_STEPS = 12;
    private static final ObjectMapper BOUNDS_JSON = new ObjectMapper();

    private PlatformContracts() { }

    public enum Role {
        DISCOVERY, TERMINOLOGY, MAPPING, DATA_PREPARATION, HARMONIZATION,
        SEMANTIC_INTEGRATION, PROVENANCE, ADMINISTRATION
    }

    public enum ScopeKind { PROJECT, GLOBAL }

    public record Scope(ScopeKind kind, String projectId) {
        public Scope {
            Objects.requireNonNull(kind, "Scope kind is required");
            if (kind == ScopeKind.PROJECT) projectId = NodeToolContracts.identifier(projectId);
            else if (projectId != null) throw new IllegalArgumentException("Global scope cannot name a project");
        }
    }

    public record Step(String tool, int version, JsonNode input) {
        public Step {
            if (tool == null || !tool.matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+")) {
                throw new IllegalArgumentException("Invalid tool name");
            }
            if (version < 1) throw new IllegalArgumentException("Invalid tool version");
            if (input == null || input.isMissingNode()
                    || input.toString().getBytes(StandardCharsets.UTF_8).length > MAX_INPUT_BYTES) {
                throw new IllegalArgumentException("Tool input is required and limited to 1 MB");
            }
            input = input.deepCopy();
        }

        public JsonNode input() { return input.deepCopy(); }
    }

    public record PlanRequest(Scope scope, List<Step> steps) {
        public PlanRequest {
            Objects.requireNonNull(scope, "Scope is required");
            steps = copySteps(steps);
            requirePlanBound(scope, steps);
        }
    }

    @JsonIgnoreType
    public record ApprovedPlan(String id, Scope scope, List<Step> steps,
                               List<ToolCallContext> contexts, Instant deadline,
                               java.util.function.Consumer<PlanProgress> observer) {
        public ApprovedPlan(String id, Scope scope, List<Step> steps, List<ToolCallContext> contexts, Instant deadline) {
            this(id,scope,steps,contexts,deadline,progress -> { });
        }
        public ApprovedPlan {
            if (id == null || !id.matches("[A-Za-z0-9_-]{1,128}")) throw new IllegalArgumentException("Invalid plan ID");
            Objects.requireNonNull(scope, "Scope is required");
            steps = copySteps(steps);
            requirePlanBound(scope, steps);
            contexts = List.copyOf(contexts);
            if (contexts.size() != steps.size()
                    || contexts.stream().map(ToolCallContext::invocationId).distinct().count() != contexts.size()) {
                throw new IllegalArgumentException("Each step requires its own invocation context");
            }
            Objects.requireNonNull(deadline, "Deadline is required");
            Objects.requireNonNull(observer, "Progress observer is required");
        }
    }

    public enum ProgressActor { SYSTEM, COORDINATOR, DISCOVERY, TERMINOLOGY, MAPPING, DATA_PREPARATION, HARMONIZATION, SEMANTIC_INTEGRATION, PROVENANCE, ADMINISTRATION }
    public enum ProgressStage { PLANNED, ASSIGNED, ACCEPTED, STARTED, COMPLETED, SUBMITTED, FAILED, CANCELLED }
    public record ProgressEvent(long sequence, Instant at, ProgressActor actor, ProgressStage stage,
                                int step, String tool, String message) { }
    public record PlanProgress(Instant updatedAt, int totalSteps, int completedSteps, List<ProgressEvent> events) {
        public PlanProgress { events=List.copyOf(events); if(events.size()>64) throw new IllegalArgumentException("Too many progress events"); }
    }

    private static List<Step> copySteps(List<Step> steps) {
        if (steps == null || steps.isEmpty() || steps.size() > MAX_STEPS) {
            throw new IllegalArgumentException("A plan requires 1 to 12 steps");
        }
        return steps.stream().map(s -> new Step(s.tool(), s.version(), s.input())).toList();
    }

    private static void requirePlanBound(Scope scope, List<Step> steps) {
        try {
            if (BOUNDS_JSON.writeValueAsBytes(java.util.Map.of("scope", scope, "steps", steps)).length > MAX_INPUT_BYTES) {
                throw new IllegalArgumentException("Total plan input is limited to 1 MB");
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            throw new IllegalArgumentException("Plan input cannot be represented as JSON");
        }
    }
}
