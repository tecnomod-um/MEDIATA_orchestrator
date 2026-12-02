package org.taniwha.agents;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import org.taniwha.tools.ToolError;

import java.time.Instant;
import java.util.List;

public final class AgentActionContracts {
    private AgentActionContracts() { }

    public enum Effect { READ, COMPUTE }
    public record Action(String id, String label, String description, boolean readOnly, int maxNodes, Effect effect) {
        public Action(String id,String label,String description,boolean readOnly,int maxNodes) {
            this(id,label,description,readOnly,maxNodes,Effect.READ);
        }
    }
    public record Catalogue(boolean enabled, List<Action> actions) {
        public Catalogue { actions = List.copyOf(actions); }
    }
    public record Submission(@NotBlank @Size(max = 128) String projectId, @Min(1) @Max(3) Integer maxNodes) {
        public Submission {
            if (projectId == null || projectId.isBlank() || projectId.trim().length() > 128)
                throw new IllegalArgumentException("A project is required");
            projectId = projectId.trim();
            maxNodes = maxNodes == null ? 3 : maxNodes;
            if (maxNodes < 1 || maxNodes > 3) throw new IllegalArgumentException("maxNodes must be between 1 and 3");
        }
    }
    public enum State { RUNNING, COMPLETED, PARTIAL, FAILED, CANCELLED }
    public record Inspection(String id, String action, String projectId, State state, Instant startedAt,
                             Instant finishedAt, AgentContracts.InspectionReport report, ToolError error,
                             org.taniwha.agents.platform.PlatformContracts.PlanProgress progress) {
        public Inspection(String id,String action,String projectId,State state,Instant startedAt,Instant finishedAt,
                          AgentContracts.InspectionReport report,ToolError error) {
            this(id,action,projectId,state,startedAt,finishedAt,report,error,null);
        }
    }
}
