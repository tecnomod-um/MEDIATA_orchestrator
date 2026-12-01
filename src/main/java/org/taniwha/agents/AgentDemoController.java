package org.taniwha.agents;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.taniwha.agents.AgentContracts.InspectionReport;
import org.taniwha.agents.AgentContracts.InspectionRequest;

import java.util.concurrent.CompletableFuture;

@RestController
@RequestMapping("/api/agents/demo")
@ConditionalOnProperty(name = "mediata.agents.enabled", havingValue = "true")
@Tag(name = "Agent demo", description = "Read-only, deterministic metadata inspection using JADE agents; no LLM.")
public class AgentDemoController {
    private final JadeDemoRuntime runtime;

    public AgentDemoController(JadeDemoRuntime runtime) {
        this.runtime = runtime;
    }

    @Operation(summary = "Run a read-only deterministic metadata inspection",
            description = "Uses JADE agents to inspect capabilities, accessible projects and nodes, and node metadata. "
                    + "No LLM is used and no dataset records are downloaded. "
                    + "Access is scoped to the authenticated caller under existing authorization rules.")
    @PostMapping("/inspect")
    public CompletableFuture<InspectionReport> inspect(Authentication authentication,
                                                        @Valid @RequestBody InspectionRequest request) {
        return runtime.inspect(authentication, request);
    }
}
