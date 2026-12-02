package org.taniwha.agents.platform;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.taniwha.tools.PlatformHelpTools;
import org.taniwha.tools.dto.PlatformHelpContracts.*;

@RestController
public class PlatformHelpController {
    private final PlatformHelpTools help;
    public PlatformHelpController(PlatformHelpTools help) { this.help=help; }
    @PostMapping("/api/agents/help")
    @Operation(summary="Explain a MEDIATA workflow for an authenticated user",description="Maintained, deterministic guidance; does not send questions to a model or read clinical data. Available independently of the optional JADE runtime.")
    public Answer explain(Authentication caller,@Valid @RequestBody Question question) {
        return help.explain(caller,question);
    }
}
