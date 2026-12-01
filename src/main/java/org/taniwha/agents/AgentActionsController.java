package org.taniwha.agents;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.taniwha.tools.*;

import java.util.List;
import static org.taniwha.agents.AgentActionContracts.*;

@RestController
@RequestMapping("/api/agents")
@Tag(name = "Agent actions", description = "Predefined, read-only JADE tasks. Executions expire after 15 minutes or a server restart.")
public class AgentActionsController {
    private final ObjectProvider<AgentInspectionService> inspections;
    private final ToolAccess access;

    public AgentActionsController(ObjectProvider<AgentInspectionService> inspections, ToolAccess access) {
        this.inspections = inspections; this.access = access;
    }

    @GetMapping("/actions")
    @Operation(summary = "List enabled predefined agent actions")
    public Catalogue catalogue(Authentication caller) {
        access.requireUser(caller);
        boolean enabled = inspections.getIfAvailable() != null;
        return new Catalogue(enabled, enabled ? List.of(new Action("inspect-project", "Inspect project",
                "Check accessible node metadata and FDP availability (up to three nodes).", true, 3),
                new Action("summarize-dataset","Summarize dataset","Compute a bounded, disclosure-controlled dataset summary.",false,1,Effect.COMPUTE)) : List.of());
    }

    @PostMapping("/inspections")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Start a project inspection", description = "Does not modify datasets. Only one active inspection per caller. Returns an execution to poll or cancel.")
    public Inspection start(Authentication caller, @Valid @RequestBody Submission request) {
        access.requireUser(caller);
        return service().start(caller, request);
    }

    @GetMapping("/inspections/{id}")
    @Operation(summary = "Read your inspection status and report")
    public Inspection get(Authentication caller, @PathVariable String id) {
        access.requireUser(caller);
        return service().get(caller, id);
    }

    @DeleteMapping("/inspections/{id}")
    @Operation(summary = "Cancel your running inspection", description = "Cancels pending work. A completed execution is returned unchanged.")
    public Inspection cancel(Authentication caller, @PathVariable String id) {
        access.requireUser(caller);
        return service().cancel(caller, id);
    }

    private AgentInspectionService service() {
        var service = inspections.getIfAvailable();
        if (service == null) throw new ToolException(ToolError.Code.CAPABILITY_DISABLED, "Agent actions are disabled",
                ToolError.Retry.NEVER, ToolError.Outcome.NOT_STARTED);
        return service;
    }
}
