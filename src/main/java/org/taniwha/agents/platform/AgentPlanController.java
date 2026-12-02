package org.taniwha.agents.platform;

import jakarta.validation.Valid;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.taniwha.tools.*;

@RestController
@RequestMapping("/api/agents/plans")
@Tag(name="Agent plans",description="Reviewable, caller-owned specialist plans. No text planner, automatic approvals, retries, or rollback.")
public class AgentPlanController {
    private final ObjectProvider<AgentPlanService> plans;
    private final ToolAccess access;

    public AgentPlanController(ObjectProvider<AgentPlanService> plans, ToolAccess access) {
        this.plans = plans; this.access = access;
    }

    @PostMapping
    @Operation(summary="Propose a typed plan without executing it",description="Validates exact step inputs, permissions and deployment capabilities; retains a reviewable fingerprint for five minutes.")
    @ResponseStatus(HttpStatus.CREATED)
    public AgentPlanService.PlanView propose(Authentication caller, @Valid @RequestBody PlatformContracts.PlanRequest request) {
        return service(caller).propose(caller, request);
    }

    @PostMapping("/{id}/run")
    @Operation(summary="Explicitly confirm and run your unchanged plan",description="Confirmation must match the reviewed fingerprint. The host grants only exact per-step operations. Repeated requests never rerun side effects. An accepted external job produces SUBMITTED and stops further delegation; its completion must be checked before proposing follow-up work.")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public AgentPlanService.PlanView run(Authentication caller, @PathVariable("id") String id,
            @RequestHeader(value = "Authorization", required = false) String bearer,
            @RequestHeader(value = "Kerberos-TGT", required = false) String tgt,
            @RequestBody RunRequest request) {
        var service = service(caller);
        if (bearer == null || !bearer.startsWith("Bearer ") || bearer.length() > 16384
                || bearer.substring(7).isBlank() || bearer.substring(7).chars().anyMatch(Character::isWhitespace)
                || (tgt != null && (tgt.isBlank() || tgt.length() > 2_000_000)))
            throw new AuthenticationCredentialsNotFoundException("An authenticated session is required");
        if (request == null || request.fingerprint() == null || !request.fingerprint().matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("A plan fingerprint is required");
        return service.run(caller, id, request.fingerprint(), bearer.substring(7), tgt);
    }

    @GetMapping("/{id}")
    @Operation(summary="Read your plan, live specialist activity, and results",description="Caller-owned progress contains bounded, real assignment, acceptance, worker-start and completion events, without credentials or tool payloads. Terminal results are retained for 15 minutes; plans are not durable across application restarts.")
    public AgentPlanService.PlanView get(Authentication caller, @PathVariable("id") String id) {
        return service(caller).get(caller, id);
    }

    @DeleteMapping("/{id}")
    @Operation(summary="Cancel your plan",description="Stops further delegation and interrupts current work where possible. Does not undo completed changes or guarantee cancellation of an external processing job.")
    public AgentPlanService.PlanView cancel(Authentication caller, @PathVariable("id") String id) {
        return service(caller).cancel(caller, id);
    }

    private AgentPlanService service(Authentication caller) {
        access.requireUser(caller);
        var service = plans.getIfAvailable();
        if (service == null) throw new ToolException(ToolError.Code.CAPABILITY_DISABLED,
                "Agent plans are disabled", ToolError.Retry.NEVER, ToolError.Outcome.NOT_STARTED);
        return service;
    }

    public record RunRequest(String fingerprint) { }
}
