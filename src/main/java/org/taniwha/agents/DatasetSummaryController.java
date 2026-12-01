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
import java.util.Set;

@RestController
@RequestMapping("/api/agents")
@Tag(name="Dataset summary agent",description="Bounded aggregate computation on one project/node/dataset. No row downloads or source modifications.")
public class DatasetSummaryController {
    private final ObjectProvider<DatasetSummaryService> summaries;
    private final ToolAccess access;
    public DatasetSummaryController(ObjectProvider<DatasetSummaryService> summaries,ToolAccess access) { this.summaries=summaries; this.access=access; }

    @GetMapping("/summary/datasets")
    @Operation(summary="List dataset choices from at most three accessible project nodes")
    public List<DatasetSummaryService.DatasetChoice> datasets(Authentication caller,@RequestParam String projectId,
            @RequestHeader("Authorization") String bearer,@RequestHeader("Kerberos-TGT") String tgt) {
        return service(caller).datasets(context(caller,bearer,tgt),projectId);
    }

    @PostMapping("/summaries") @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary="Authorize a bounded dataset summary",description="Profiles once, validates released feature types, then optionally computes the explicitly requested filtered cohort once. No invented criteria, transformations or raw data transfer. Closing the UI does not cancel the task. Results expire after 15 minutes or restart.")
    public DatasetSummaryService.Execution start(Authentication caller,@RequestHeader("Authorization") String bearer,
            @RequestHeader("Kerberos-TGT") String tgt,@Valid @RequestBody DatasetSummaryContracts.Request request) {
        return service(caller).start(context(caller,bearer,tgt),request);
    }
    @GetMapping("/summaries/{id}") @Operation(summary="Read your dataset summary execution")
    public DatasetSummaryService.Execution get(Authentication caller,@PathVariable String id) { return service(caller).get(caller,id); }
    @DeleteMapping("/summaries/{id}") @Operation(summary="Stop your summary agent",description="Stops further planning and requests cancellation of its active node discovery job where possible; does not undo completed aggregate computation.")
    public DatasetSummaryService.Execution cancel(Authentication caller,@PathVariable String id) { return service(caller).cancel(caller,id); }

    private DatasetSummaryService service(Authentication caller) {
        access.requireUser(caller);
        var service=summaries.getIfAvailable();
        if(service==null) throw new ToolException(ToolError.Code.CAPABILITY_DISABLED,"Agent actions are disabled",ToolError.Retry.NEVER,ToolError.Outcome.NOT_STARTED);
        return service;
    }
    private ToolCallContext context(Authentication caller,String bearer,String tgt) {
        if(bearer==null || !bearer.startsWith("Bearer ") || bearer.length()>16384 || tgt==null || tgt.isBlank() || tgt.length()>2_000_000)
            throw new org.springframework.security.authentication.AuthenticationCredentialsNotFoundException("An authenticated Kerberos session is required");
        return new ToolCallContext(caller,bearer.substring(7),tgt,Set.of());
    }
}
