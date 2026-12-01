package org.taniwha.tools;

import org.springframework.stereotype.Component;
import org.taniwha.service.SystemService;

/** Deployment configuration is separate from per-request dependency health. */
@Component
public class ToolAvailability {
    private final SystemService system;
    public ToolAvailability(SystemService system) { this.system = system; }

    public boolean enabled(ToolOperation.Capability capability) {
        return switch (capability) {
            case CORE, SNOMED -> true;
            case RDF_BUILDER -> system.getCapabilities().isSemanticIntegration();
            case FHIR -> system.getCapabilities().isHl7fhir();
        };
    }

    public void require(ToolOperation.Capability capability) {
        if (!enabled(capability)) throw new ToolException(ToolError.Code.CAPABILITY_DISABLED,
                "This capability is disabled in this deployment", ToolError.Retry.NEVER, ToolError.Outcome.NOT_STARTED);
    }
}
