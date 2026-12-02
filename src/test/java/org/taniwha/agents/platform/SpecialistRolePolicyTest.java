package org.taniwha.agents.platform;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.taniwha.tools.*;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.taniwha.agents.platform.PlatformContracts.Role.*;

class SpecialistRolePolicyTest {
    @Test
    void allActualOperationsHaveExactlyTheAuditedAssignments() {
        var availability = mock(ToolAvailability.class);
        when(availability.enabled(any())).thenReturn(true);
        List<ToolProvider> providers = List.of(mock(DiscoveryTools.class), mock(NodeMetadataTools.class), mock(NodeFileTools.class),
                mock(NodeDatasetTools.class), mock(MappingTools.class), mock(CsvTools.class), mock(TerminologyTools.class),
                mock(WorkspaceTools.class), mock(ProvenanceTools.class), mock(SecurePoolingTools.class), mock(FhirTools.class), mock(MappingPreparationTools.class), mock(PlatformHelpTools.class));
        var catalog = new ToolCatalog(providers, availability);
        var policy = new SpecialistRolePolicy(catalog);
        var grouped = catalog.operations().stream().collect(Collectors.groupingBy(d -> policy.roleFor(d.name()),
                Collectors.mapping(ToolCatalog.Descriptor::name, Collectors.toSet())));
        assertThat(catalog.operations()).hasSize(48);
        assertThat(grouped.get(DISCOVERY)).containsExactlyInAnyOrder("system.capabilities", "projects.list", "nodes.list", "nodes.metadata",
                "nodes.health", "nodes.connect", "nodes.fdp_metadata", "nodes.dcat_raw", "node_files.list", "node_files.read_elements",
                "datasets.extract_elements", "datasets.profile", "datasets.filter", "node_jobs.status", "node_jobs.result", "node_jobs.cancel", "platform.help");
        assertThat(grouped.get(TERMINOLOGY)).containsExactlyInAnyOrder("terminology.search_snomed", "ontology.search_classes", "ontology.class_fields");
        assertThat(grouped.get(MAPPING)).containsExactlyInAnyOrder("schema.get", "mappings.suggest", "mappings.enrich", "columns.rank_similar", "semantic_cde.score_candidates", "mappings.draft_from_datasets");
        assertThat(grouped.get(DATA_PREPARATION)).containsExactlyInAnyOrder("csv.reformat", "cleaning.validate", "cleaning.normalization_stats", "cleaning.start", "node_files.save_elements");
        assertThat(grouped.get(HARMONIZATION)).containsExactly("harmonization.start");
        assertThat(grouped.get(SEMANTIC_INTEGRATION)).containsExactlyInAnyOrder("semantic_cde.registry_matches", "semantic_cde.process", "rdf.generate", "fhir.example_clusters");
        assertThat(grouped.get(PROVENANCE)).containsExactlyInAnyOrder("provenance.list_activity", "provenance.get_activity", "provenance.export");
        assertThat(grouped.get(ADMINISTRATION)).containsExactlyInAnyOrder("projects.save", "schema.save", "schema.remove", "node_files.shareability",
                "nodes.fdp_publish", "node_files.rename", "node_files.delete", "datasets.approximate_pool", "datasets.secure_pool");
        assertThat(catalog.operations()).noneMatch(d -> d.name().startsWith("users.") || d.name().startsWith("security."));
    }

    @Test
    void startupFailsForUnclassifiedRegisteredTool() {
        var catalog = new ToolCatalog(List.of(new UnknownTools()), mock(ToolAvailability.class));
        assertThatThrownBy(() -> new SpecialistRolePolicy(catalog)).isInstanceOf(IllegalStateException.class).hasMessageContaining("unclassified.operation");
        assertThatThrownBy(() -> new SpecialistRolePolicy(new ToolCatalog(List.of(), mock(ToolAvailability.class))).roleFor("users.list"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void disabledMasterFlagDoesNotRequireToolDependencies() {
        try (var runtime = new AnnotationConfigApplicationContext()) {
            runtime.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                    "test", Map.of("mediata.agents.enabled", "false")));
            runtime.register(AgentToolBridge.class, SpecialistRolePolicy.class);
            runtime.refresh();
            assertThat(runtime.getBeansOfType(AgentToolBridge.class)).isEmpty();
            assertThat(runtime.getBeansOfType(SpecialistRolePolicy.class)).isEmpty();
        }
    }

    public static class UnknownTools implements ToolProvider {
        @ToolOperation(name = "unclassified.operation", description = "Unclassified test operation")
        public String operation(org.springframework.security.core.Authentication caller) { return "unused"; }
    }
}
