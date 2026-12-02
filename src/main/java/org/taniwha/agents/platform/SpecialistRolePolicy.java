package org.taniwha.agents.platform;

import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.taniwha.tools.ToolCatalog;
import org.taniwha.agents.platform.PlatformContracts.Role;

import java.util.HashMap;
import java.util.Map;

@Component
@ConditionalOnProperty(name = "mediata.agents.enabled", havingValue = "true")
public class SpecialistRolePolicy {
    private static final Map<String, Role> ROLES = assignments();

    public SpecialistRolePolicy(ToolCatalog catalog) {
        for (var descriptor : catalog.operations()) {
            if (!ROLES.containsKey(descriptor.name())) {
                throw new IllegalStateException("Unclassified registered tool: " + descriptor.name());
            }
        }
    }

    public Role roleFor(String tool) {
        Role role = ROLES.get(tool);
        if (role == null) throw new IllegalArgumentException("Unclassified tool");
        return role;
    }

    private static Map<String, Role> assignments() {
        var roles = new HashMap<String, Role>();
        assign(roles, Role.DISCOVERY, "system.capabilities", "projects.list", "nodes.list", "nodes.metadata",
                "nodes.health", "nodes.connect", "nodes.fdp_metadata", "nodes.dcat_raw", "node_files.list",
                "node_files.read_elements", "datasets.extract_elements", "datasets.profile", "datasets.filter",
                "node_jobs.status", "node_jobs.result", "node_jobs.cancel", "platform.help");
        assign(roles, Role.TERMINOLOGY, "terminology.search_snomed", "ontology.search_classes", "ontology.class_fields");
        assign(roles, Role.MAPPING, "schema.get", "mappings.suggest", "mappings.enrich", "columns.rank_similar",
                "semantic_cde.score_candidates", "mappings.draft_from_datasets");
        assign(roles, Role.DATA_PREPARATION, "csv.reformat", "cleaning.validate", "cleaning.normalization_stats",
                "cleaning.start", "node_files.save_elements");
        assign(roles, Role.HARMONIZATION, "harmonization.start");
        assign(roles, Role.SEMANTIC_INTEGRATION, "semantic_cde.registry_matches", "semantic_cde.process",
                "rdf.generate", "fhir.example_clusters");
        assign(roles, Role.PROVENANCE, "provenance.list_activity", "provenance.get_activity", "provenance.export");
        assign(roles, Role.ADMINISTRATION, "projects.save", "schema.save", "schema.remove", "node_files.shareability",
                "nodes.fdp_publish", "node_files.rename", "node_files.delete", "datasets.approximate_pool", "datasets.secure_pool");
        return Map.copyOf(roles);
    }

    private static void assign(Map<String, Role> roles, Role role, String... names) {
        for (String name : names) {
            if (roles.putIfAbsent(name, role) != null) throw new IllegalStateException("Duplicate role assignment: " + name);
        }
    }
}
