package org.taniwha.tools;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.taniwha.service.FHIRService;
import org.taniwha.service.SystemService;
import org.taniwha.tools.dto.FhirToolContracts.*;

import java.io.IOException;
import java.util.Map;

@Component
public class FhirTools implements ToolProvider {
    private final FHIRService fhir;
    private final SystemService system;
    private final ToolAccess access;
    private final ObjectMapper mapper;

    public FhirTools(FHIRService fhir, SystemService system, ToolAccess access, ObjectMapper mapper) {
        this.fhir = fhir;
        this.system = system;
        this.access = access;
        this.mapper = mapper;
    }

    @ToolOperation(name = "fhir.example_clusters", capability = ToolOperation.Capability.FHIR, description = "Read the fixed demonstration cluster fixture from the existing FHIR service. Does not cluster supplied data, generate FHIR resources, or call the optional Python API. Requires the configured HL7 FHIR capability; the flag does not verify service health.")
    public ExampleClustersResult exampleClusters(Authentication caller, ExampleClustersQuery query) {
        access.requireUser(caller);
        Assert.notNull(query, "Example clusters query is required");
        if (!system.getCapabilities().isHl7fhir()) {
            throw new ToolException(ToolError.Code.CAPABILITY_DISABLED,
                    "HL7 FHIR capability is disabled for this deployment",
                    ToolError.Retry.NEVER, ToolError.Outcome.NOT_STARTED);
        }
        String fixture;
        try {
            fixture = fhir.processClusters("{}");
        } catch (IOException failure) {
            throw new ToolException(ToolError.Code.RESULT_UNAVAILABLE,
                    "The FHIR demonstration fixture could not be loaded",
                    ToolError.Retry.NEVER, ToolError.Outcome.NOT_STARTED);
        }
        Map<String, Map<String, String>> clusters;
        try {
            if (fixture == null) throw new IllegalArgumentException("Missing fixture");
            JsonNode document = mapper.readerFor(JsonNode.class)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(fixture);
            if (document == null || !document.isObject()) {
                throw new IllegalArgumentException("Invalid fixture structure");
            }
            for (JsonNode attributes : document) {
                if (!attributes.isObject()) throw new IllegalArgumentException("Invalid fixture cluster");
                for (JsonNode description : attributes) {
                    if (!description.isTextual()) throw new IllegalArgumentException("Invalid fixture description");
                }
            }
            clusters = mapper.convertValue(document, new TypeReference<Map<String, Map<String, String>>>() { });
        } catch (JsonProcessingException | IllegalArgumentException failure) {
            throw new ToolException(ToolError.Code.INVALID_DEPENDENCY_RESPONSE,
                    "The FHIR demonstration fixture has an invalid format",
                    ToolError.Retry.NEVER, ToolError.Outcome.NOT_STARTED);
        }
        return new ExampleClustersResult(true, ResultKind.EXAMPLE_FIXTURE, "static/only_clusters_resQ_sk.json",
                "Fixed demonstration data, not generated from user input and not FHIR resources. "
                        + "The current Java service does not invoke the optional Python FHIR API.", clusters);
    }
}
