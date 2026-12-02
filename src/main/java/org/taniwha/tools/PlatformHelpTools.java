package org.taniwha.tools;

import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.taniwha.service.SystemService;
import org.taniwha.tools.dto.PlatformHelpContracts.*;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;

@Component
public class PlatformHelpTools implements ToolProvider {
    private final ToolAccess access;
    private final SystemService system;
    public PlatformHelpTools(ToolAccess access,SystemService system) { this.access=access; this.system=system; }

    @ToolOperation(name="platform.help", description="Explain supported MEDIATA workflows from maintained, deterministic guidance. Accepts an explicit topic or a short English/Spanish question; unknown questions return a topic-selection fallback. Does not read patient data, execute work, use a language model, or answer clinical questions.")
    public Answer explain(Authentication caller,Question request) {
        access.requireUser(caller);
        if(request==null) throw new IllegalArgumentException("A help topic or question is required");
        Topic inferred=request.topic()==Topic.AUTO?infer(request.question()):request.topic();
        boolean matched=inferred!=null;
        Topic topic=matched?inferred:Topic.OVERVIEW;
        var caps=system.getCapabilities();
        String title,explanation; List<String> steps,limitations,views;
        switch(topic) {
            case PROJECTS -> {
                title="Projects and nodes"; explanation="A project groups participating nodes and the users allowed to work with them. A visible registration is not by itself proof that every node service is available.";
                steps=List.of("Choose a project from Projects.","Open Nodes and connect to the nodes you are allowed to use.","Load a dataset in Discovery or its variable metadata in Alignment.");
                limitations=List.of("Project membership and node access are checked by the server; agent actions cannot bypass them."); views=List.of("projects","nodes");
            }
            case DISCOVERY -> {
                title="Inspecting datasets"; explanation="Discovery computes descriptive statistics at the node and displays the aggregates released by that node.";
                steps=List.of("Connect to a project node, then open Discovery.","Choose datasets in the file picker.","Inspect distributions and statistics, or apply explicit filters.","Use Summarize dataset in the agent panel for a bounded aggregate overview and optional refinement.");
                limitations=List.of("Missing results can mean disclosure suppression, not missing source data.","Agent summaries do not invent cohort criteria or download patient rows."); views=List.of("nodes","discovery");
            }
            case HARMONIZATION -> {
                title="Harmonizing datasets"; explanation="Alignment defines how source variables and values become a target representation. Suggestions are drafts, not confirmation of clinical equivalence.";
                steps=List.of("Load variable metadata in Alignment.","Annotate terminology when known and select source variables.","Define or review the target variables and value-conversion rules.","Use Process datasets to assign source files and review the transformation before execution.","The agent can draft mappings from node metadata and an explicit target schema; applying mappings is a separate confirmed task.");
                limitations=List.of("A side-effect-free harmonization simulation is not implemented.","Plan approval binds request inputs, not immutable source-file versions.","Clinical suitability requires qualified human review."); views=List.of("alignment");
            }
            case TERMINOLOGY -> {
                title="Terminology annotations"; explanation="SNOMED CT annotations describe the meaning of a variable or a value. An annotation is not itself a value transformation.";
                steps=List.of("Use a source variable's annotation control in Alignment to search SNOMED CT.","Review the preferred term and identifier before selecting a concept.","Use Find SNOMED CT concepts in agent tasks for a read-only terminology lookup.");
                limitations=List.of("Search depends on the configured Snowstorm service being reachable.","A matching label does not establish that two clinical measurements are equivalent."); views=List.of("alignment");
            }
            case PROVENANCE -> {
                title="Dataset provenance"; explanation="Provenance records significant access and transformation events and can link a derived dataset to its source and mapping specification.";
                steps=List.of("Choose the relevant project.","Use Inspect project provenance to retrieve its available lineage.","Inspect a node's FDP metadata for dataset and distribution descriptions.");
                limitations=List.of("Detailed activity-journal endpoints require administrator access.","Missing lineage does not prove that no historical changes occurred."); views=List.of("nodes");
            }
            case PRIVACY -> {
                title="Access and disclosure controls"; explanation="Permission checks control who can use a project and node. Node disclosure rules control which aggregates may be released. These are separate protections.";
                steps=List.of("Use only the projects and nodes assigned to your account.","Respect withheld results; do not try to reconstruct them with repeated or differenced filters.","Do not put patient records or credentials into help questions or imported agent plans.");
                limitations=List.of("Authentication is not transport encryption; deployment connections need suitable transport protection.","This help tool reads no clinical records and cannot authorize access."); views=List.of("projects","discovery");
            }
            case AGENT_TASKS -> {
                title="Agent tasks and multiple users"; explanation="The panel is one user entry point. Plans have separate coordinators that delegate to shared specialist agents; they do not share user credentials or results.";
                steps=List.of("Select a project and task.","Review the selected data, options and any warning before confirming.","Keep the task result or check its progress; closing the panel does not cancel it.");
                limitations=List.of("Tasks run with your existing permissions.","The current system uses bounded, programmed workflows, not a free-form autonomous planner.","One active plan per account is allowed. Shared execution capacity is bounded; busy requests can be rejected without running.","Plan history is temporary and is not retained across orchestrator restarts."); views=List.of("nodes","discovery","alignment");
            }
            case OPTIONAL_SERVICES -> {
                title="Optional services"; explanation="Semantic integration and FHIR interfaces depend on deployment configuration. Configuration flags do not guarantee that an external service is healthy.";
                steps=List.of("Use the views enabled in this deployment.","Check the reported service error when a configured dependency is unavailable.");
                limitations=List.of("The existing FHIR cluster tool returns an example fixture; it is not a real FHIR resource generator.","RDF generation requires the RDF-builder service."); views=List.of("semanticintegration","hl7fhir");
            }
            case TROUBLESHOOTING -> {
                title="When a task does not work"; explanation="Check the reported state before repeating an operation. A timeout does not always mean that a remote change did not happen.";
                steps=List.of("Confirm that you are logged in and using the intended project.","Check node and optional-service availability.","Refresh an existing task's status before submitting more work.","If execution may have changed data, reconcile its outcome before retrying.");
                limitations=List.of("Cancellation does not undo completed changes.","Cleaning and harmonization jobs do not currently support guaranteed cancellation or automatic rollback."); views=List.of("nodes");
            }
            default -> {
                title="MEDIATA"; explanation=matched?"MEDIATA supports federated dataset discovery, terminology annotation, harmonization and provenance while keeping source datasets at their data-holding nodes.":"I could not match that question reliably. Choose a help topic; I can explain platform workflows, but not provide clinical advice.";
                steps=List.of("Choose a project and connect to its nodes.","Use Discovery to inspect released statistics.","Use Alignment to review mappings and process datasets.","Use the agent panel for supported, permission-checked tasks.");
                limitations=List.of("Dataset upload, mapping-artifact persistence and a harmonization dry run are not yet exposed as agent tools.","Credential management and security permissions are intentionally not agent tools."); views=List.of("projects","nodes","discovery","alignment");
            }
        }
        return new Answer(topic,title,explanation,steps,limitations,views,matched,caps.isSemanticIntegration(),caps.isHl7fhir());
    }

    private Topic infer(String question) {
        if(question.isBlank()) return Topic.OVERVIEW;
        String text=Normalizer.normalize(question,Normalizer.Form.NFD).replaceAll("\\p{M}","").toLowerCase(Locale.ROOT);
        if(has(text,"privacy","private","patient","raw data","security","privacidad","paciente")) return Topic.PRIVACY;
        if(has(text,"error","fail","unavailable","login","no funciona")) return Topic.TROUBLESHOOTING;
        if(has(text,"snomed","terminolog","annotat","anotac")) return Topic.TERMINOLOGY;
        if(has(text,"provenance","lineage","audit","trazab","origen")) return Topic.PROVENANCE;
        if(has(text,"harmon","mapping","crosswalk","align","armoniz","mapeo")) return Topic.HARMONIZATION;
        if(has(text,"filter","statistic","stats","profile","discovery","estadistic","filtro")) return Topic.DISCOVERY;
        if(has(text,"agent","tool","coordinator","multiple users","varios usuarios")) return Topic.AGENT_TASKS;
        if(has(text,"fhir","rdf","optional","ontology","ontolog")) return Topic.OPTIONAL_SERVICES;
        if(has(text,"project","node","proyecto","nodo")) return Topic.PROJECTS;
        if(has(text,"mediata","platform","plataforma")) return Topic.OVERVIEW;
        return null;
    }
    private static boolean has(String text,String... words) { for(String word:words) if(text.contains(word)) return true; return false; }
}
