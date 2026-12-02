package org.taniwha.agents.platform;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.taniwha.tools.ToolAccess;
import org.taniwha.tools.ToolCatalog;
import org.taniwha.tools.ToolOperation;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@RestController
@Tag(name="Agent platform",description="Typed specialist capabilities and honest workflow readiness; no credentials or clinical rows.")
public class PlatformCapabilitiesController {
    public enum Mode { DEDICATED_WORKFLOW, REVIEWED_TOOL_PLAN, BLOCKED }
    public record Specialist(PlatformContracts.Role role,List<ToolCatalog.Descriptor> tools) { }
    public record Workflow(String id,String label,Mode mode,boolean available,boolean requiresChangeApproval,
                           List<String> tools,List<String> requiredInputs,List<String> outputs,List<String> limitations) { }
    public record Gap(String code,String description) { }
    public record Capabilities(boolean enabled,int contractVersion,int maxPlanSteps,
                               List<Specialist> specialists,List<Workflow> workflows,List<Gap> gaps,List<String> humanOnly) { }
    private final ObjectProvider<AgentToolBridge> bridges;
    private final ObjectProvider<SpecialistRolePolicy> policies;
    private final ToolAccess access;

    public PlatformCapabilitiesController(ObjectProvider<AgentToolBridge> bridges,
            ObjectProvider<SpecialistRolePolicy> policies,ToolAccess access) {
        this.bridges=bridges; this.policies=policies; this.access=access;
    }

    @GetMapping("/api/agents/capabilities")
    @Operation(summary="Describe specialist tools, schemas, approval requirements, and workflow gaps",
            description="Reviewed plans use explicit typed inputs for each step. No output bindings, inferred mappings, or LLM planner are implied. Tool completion can mean an external job was accepted, not finished. Input-specific permissions are checked again at execution.")
    public Capabilities capabilities(Authentication caller) {
        access.requireUser(caller);
        var bridge=bridges.getIfAvailable();
        if(bridge==null) return new Capabilities(false,1,12,List.of(),List.of(),gaps(),humanOnly());
        var policy=policies.getObject();
        var tools=bridge.catalogue();
        var specialists=new ArrayList<Specialist>();
        for(var role:PlatformContracts.Role.values()) specialists.add(new Specialist(role,
                tools.stream().filter(tool->policy.roleFor(tool.name())==role).toList()));
        Map<String,ToolCatalog.Descriptor> byName=tools.stream().collect(Collectors.toMap(ToolCatalog.Descriptor::name,Function.identity()));
        return new Capabilities(true,1,12,List.copyOf(specialists),workflows(byName),gaps(),humanOnly());
    }

    private List<Workflow> workflows(Map<String,ToolCatalog.Descriptor> tools) {
        var result=new ArrayList<Workflow>();
        result.add(definition(tools,"inspect-project","Inspect project",Mode.DEDICATED_WORKFLOW,
                List.of("system.capabilities","projects.list","nodes.list","nodes.metadata","nodes.fdp_metadata"),
                List.of("projectId","maxNodes"),List.of("Node metadata/FDP availability","FIPA trace"),List.of()));
        result.add(definition(tools,"summarize-dataset","Summarize dataset",Mode.DEDICATED_WORKFLOW,
                List.of("datasets.profile","datasets.filter"),List.of("projectId","nodeId","fileName","Optional variables and explicit filters"),
                List.of("Released aggregates","Suppression notices","Decisions and FIPA trace"),List.of("Filtering is conditional; cohort criteria are never invented.")));
        result.add(definition(tools,"draft-harmonization","Draft harmonization mappings",Mode.REVIEWED_TOOL_PLAN,
                List.of("datasets.extract_elements","mappings.suggest"),List.of("Project-scoped source datasets","Explicit target schema","Column metadata for the suggestion step"),
                List.of("Source element metadata","Draft mappings, not applied"),List.of("Step inputs are explicit; automatic output-to-input conversion is not implemented.","Clinical suitability requires human review.")));
        result.add(definition(tools,"find-registry-transformations","Find registry transformations",Mode.REVIEWED_TOOL_PLAN,
                List.of("semantic_cde.registry_matches","semantic_cde.score_candidates"),List.of("Source dataset","Explicit candidates to score"),
                List.of("Registry matches","Candidate scores"),List.of("A score is not approval to execute a clinical transformation.")));
        result.add(definition(tools,"validate-cleaning","Validate cleaning options",Mode.REVIEWED_TOOL_PLAN,
                List.of("cleaning.validate"),List.of("Source dataset","Typed cleaning options"),List.of("Node validation response"),List.of("Cleaning validation is not a harmonization dry run.")));
        result.add(definition(tools,"apply-cleaning","Apply reviewed cleaning",Mode.REVIEWED_TOOL_PLAN,
                List.of("cleaning.start"),List.of("Exact source file","Reviewed cleaning options"),List.of("Processing result or owned job reference"),
                List.of("Can modify the source file in place.","Cancellation is not supported for cleaning jobs.")));
        result.add(definition(tools,"harmonize-datasets","Execute reviewed harmonization",Mode.REVIEWED_TOOL_PLAN,
                List.of("harmonization.start"),List.of("Source-to-mapping file assignments","Exact reviewed mapping specification","Optional reviewed cleaning"),
                List.of("Processing result or owned job reference"),List.of("No side-effect-free harmonization simulation exists.","Job acceptance is not proof of completed harmonization.","No automatic rollback or cleaning/harmonization job cancellation.")));
        result.add(definition(tools,"verify-provenance","Inspect harmonization provenance",Mode.REVIEWED_TOOL_PLAN,
                List.of("nodes.fdp_metadata","provenance.export"),List.of("Project/node","Explicit FDP resource"),
                List.of("FDP metadata","PROV-O document"),List.of("Lineage metadata does not establish clinical equivalence.")));
        result.add(definition(tools,"generate-rdf","Generate RDF",Mode.REVIEWED_TOOL_PLAN,
                List.of("rdf.generate"),List.of("Explicit semantic mapping CSV"),List.of("RDF-builder response"),List.of("Requires the optional RDF-builder capability.")));
        result.add(new Workflow("validate-harmonization","Simulate harmonization",Mode.BLOCKED,false,false,List.of(),
                List.of("Reviewed mapping and sources"),List.of(),List.of("A node-side, side-effect-free mapping dry run is not implemented.")));
        result.add(new Workflow("generate-fhir","Generate FHIR resources",Mode.BLOCKED,false,false,List.of(),List.of(),List.of(),
                List.of("The existing FHIR operation returns a fixed example fixture; it is not resource generation.")));
        return List.copyOf(result);
    }

    private Workflow definition(Map<String,ToolCatalog.Descriptor> catalogue,String id,String label,Mode mode,
            List<String> tools,List<String> inputs,List<String> outputs,List<String> limitations) {
        if(tools.stream().anyMatch(name->!catalogue.containsKey(name))) throw new IllegalStateException("Workflow references an uncatalogued tool");
        boolean available=tools.stream().allMatch(name->catalogue.get(name).enabled());
        boolean approval=tools.stream().map(catalogue::get).anyMatch(tool->tool.effect()==ToolOperation.Effect.WRITE
                || tool.effect()==ToolOperation.Effect.START_PROCESSING);
        return new Workflow(id,label,mode,available,approval,tools,inputs,outputs,limitations);
    }

    private static List<Gap> gaps() {
        return List.of(new Gap("NO_HARMONIZATION_DRY_RUN","Mapping validation during execution is not a simulation."),
                new Gap("NO_OUTPUT_PROFILE_CATEGORY","Profiling transformed outputs needs an explicit supported output reference contract."),
                new Gap("FHIR_EXAMPLE_ONLY","No real FHIR resource generator is implemented."),
                new Gap("SCHEMA_IS_GLOBAL","The current common schema is global and in memory, not project-scoped persistent state."),
                new Gap("NO_UPLOAD_OR_MAPPING_SAVE_TOOL","Dataset upload and mapping-artifact persistence have no agent tool yet."),
                new Gap("SOURCE_CONTENT_NOT_PINNED","Plan fingerprints bind typed requests, not the contents of mutable node files; source versions still need verification."),
                new Gap("NO_DYNAMIC_BINDINGS","Plans contain explicit step inputs; they do not infer dataflow or clinically valid mappings."));
    }
    private static List<String> humanOnly() {
        return List.of("Authentication and credential management","User registration and security permissions",
                "Node registration, heartbeat, and deregistration","Arbitrary HTTP proxying","Trusted-node provenance ingestion",
                "Approval of new or changed execution plans");
    }
}
