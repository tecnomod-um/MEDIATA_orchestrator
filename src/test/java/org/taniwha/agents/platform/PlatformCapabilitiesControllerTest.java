package org.taniwha.agents.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.taniwha.tools.*;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PlatformCapabilitiesControllerTest {
    @SuppressWarnings("unchecked") private final ObjectProvider<AgentToolBridge> bridges=mock(ObjectProvider.class);
    @SuppressWarnings("unchecked") private final ObjectProvider<SpecialistRolePolicy> policies=mock(ObjectProvider.class);
    private final PlatformCapabilitiesController controller=new PlatformCapabilitiesController(bridges,policies,new ToolAccess(null,null));
    private final org.springframework.security.core.Authentication caller=UsernamePasswordAuthenticationToken.authenticated("alice",null,List.of());

    @Test void disabledPlatformDoesNotAdvertiseExecutableSpecialists() {
        var result=controller.capabilities(caller);
        assertThat(result.enabled()).isFalse(); assertThat(result.specialists()).isEmpty();
        assertThat(result.workflows()).isEmpty(); assertThat(result.gaps()).isNotEmpty();
        assertThatThrownBy(()->controller.capabilities(null)).isInstanceOf(org.springframework.security.core.AuthenticationException.class);
    }
    @Test void definitionsSeparateRealToolsFromMissingWorkflowsAndRespectOptionalServices() {
        var bridge=mock(AgentToolBridge.class);
        var policy=new SpecialistRolePolicy(mock(ToolCatalog.class));
        when(bridges.getIfAvailable()).thenReturn(bridge); when(policies.getObject()).thenReturn(policy);
        var names=List.of("system.capabilities","projects.list","nodes.list","nodes.metadata","nodes.fdp_metadata",
                "datasets.profile","datasets.filter","datasets.extract_elements","mappings.suggest","mappings.draft_from_datasets",
                "semantic_cde.registry_matches","semantic_cde.score_candidates","cleaning.validate","cleaning.start",
                "harmonization.start","provenance.export","rdf.generate");
        when(bridge.catalogue()).thenReturn(names.stream().map(this::descriptor).toList());
        var result=controller.capabilities(caller);
        assertThat(result.enabled()).isTrue();
        assertThat(result.specialists().stream().mapToInt(role->role.tools().size()).sum()).isEqualTo(names.size());
        assertThat(result.workflows().stream().filter(w->w.id().equals("harmonize-datasets")).findFirst().orElseThrow().requiresChangeApproval()).isTrue();
        assertThat(result.workflows().stream().filter(w->w.id().equals("generate-rdf")).findFirst().orElseThrow().available()).isFalse();
        assertThat(result.workflows().stream().filter(w->w.id().equals("generate-fhir") || w.id().equals("validate-harmonization")))
                .allMatch(w->w.mode()==PlatformCapabilitiesController.Mode.BLOCKED && !w.available());
        assertThat(result.humanOnly()).contains("Approval of new or changed execution plans");
    }
    private ToolCatalog.Descriptor descriptor(String name) {
        var json=new ObjectMapper();
        var effect=name.endsWith(".start")?ToolOperation.Effect.START_PROCESSING:ToolOperation.Effect.READ_ONLY;
        return new ToolCatalog.Descriptor(name,"Tool",effect,ToolOperation.Permission.AUTHENTICATED,
                Void.class,String.class,1,ToolOperation.Execution.SYNCHRONOUS,false,ToolError.Retry.SAFE_TO_RETRY,0,
                json.createObjectNode(),json.createObjectNode(),ToolOperation.Capability.CORE,!name.equals("rdf.generate"));
    }
}
