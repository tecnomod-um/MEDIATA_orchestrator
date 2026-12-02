package org.taniwha.agents.platform;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.taniwha.tools.*;
import org.taniwha.tools.dto.NodeToolContracts.*;
import java.util.List;
import java.util.Set;

@RestController
@RequestMapping("/api/agents/choices")
public class AgentChoicesController {
    private final ObjectProvider<AgentPlanService> plans;
    private final NodeFileTools files;
    private final ToolAccess access;
    public AgentChoicesController(ObjectProvider<AgentPlanService> plans, NodeFileTools files, ToolAccess access) {
        this.plans=plans; this.files=files; this.access=access;
    }

    @PostMapping("/files")
    @Operation(summary="List project-scoped node files for an agent task selector", description="Only names, sizes and timestamps are returned. Uses the existing verified node transport and current caller permissions. Does not read file contents or execute a plan.")
    public List<FileInfo> files(Authentication caller, @Valid @RequestBody FilesQuery request,
            @RequestHeader("Authorization") String bearer, @RequestHeader("Kerberos-TGT") String tgt) {
        access.requireUser(caller);
        if (plans.getIfAvailable()==null) throw new ToolException(ToolError.Code.CAPABILITY_DISABLED,
                "Agent plans are disabled",ToolError.Retry.NEVER,ToolError.Outcome.NOT_STARTED);
        if (request.node().projectId()==null) throw new IllegalArgumentException("An explicit project is required");
        access.requireProjectNode(caller,request.node().projectId(),request.node().nodeId());
        if (!bearer.startsWith("Bearer ") || bearer.length()>16384 || bearer.substring(7).isBlank()
                || bearer.substring(7).chars().anyMatch(Character::isWhitespace) || tgt.isBlank() || tgt.length()>2_000_000)
            throw new AuthenticationCredentialsNotFoundException("An authenticated Kerberos session is required");
        return files.list(new ToolCallContext(caller,bearer.substring(7),tgt,Set.of()),request);
    }
}
