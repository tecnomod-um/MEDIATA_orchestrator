package org.taniwha.agents;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.taniwha.agents.AgentContracts.*;
import org.taniwha.dto.SystemCapabilitiesDTO;
import org.taniwha.model.NodeMetadata;
import org.taniwha.tools.*;
import org.taniwha.tools.dto.DiscoveryToolContracts.*;
import org.taniwha.tools.dto.NodeToolContracts.*;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReadToolAdapterTest {
    private final DiscoveryTools discovery = mock(DiscoveryTools.class);
    private final NodeMetadataTools metadata = mock(NodeMetadataTools.class);
    private final ObjectMapper json = new ObjectMapper();
    private final ReadToolAdapter adapter = new ReadToolAdapter(discovery, metadata, json);

    @Test
    void dispatchesExactlyFiveTypedReadCallsRetainingCallerAndContext() {
        var caller = UsernamePasswordAuthenticationToken.authenticated("alice", "host-secret", List.of());
        var context = new ToolCallContext(caller, "host-token", "host-tgt", Set.of());
        var query = new NodeQuery("project-1");
        var node = new Node("node-1", "project-1");
        var fdp = new FdpQuery(node, FdpResource.ROOT, null);
        var capabilities = new SystemCapabilitiesDTO(true, false);
        var projects = List.of(new ProjectSummary("project-1", "Project", "Description"));
        var nodes = List.of(new NodeRegistration("node-1", "Node", "Description"));
        var document = new NodeMetadata();
        document.setSourceFile("catalog.ttl");
        var fdpDocument = new MetadataDocument("text/turtle", "<urn:node> <urn:type> <urn:catalog> .");
        when(discovery.capabilities(same(caller))).thenReturn(capabilities);
        when(discovery.projects(same(caller))).thenReturn(projects);
        when(discovery.nodes(same(caller), same(query))).thenReturn(nodes);
        when(metadata.metadata(same(context), same(node))).thenReturn(document);
        when(metadata.fdp(same(context), same(fdp))).thenReturn(fdpDocument);

        assertThat(adapter.execute(context, new Capabilities())).isEqualTo(json.valueToTree(capabilities));
        assertThat(adapter.execute(context, new Projects())).isEqualTo(json.valueToTree(projects));
        assertThat(adapter.execute(context, new ListNodes(query))).isEqualTo(json.valueToTree(nodes));
        assertThat(adapter.execute(context, new Metadata(node))).isEqualTo(json.valueToTree(document));
        assertThat(adapter.execute(context, new Fdp(fdp))).isEqualTo(json.valueToTree(fdpDocument));

        verify(discovery).capabilities(same(caller));
        verify(discovery).projects(same(caller));
        verify(discovery).nodes(same(caller), same(query));
        verify(metadata).metadata(same(context), same(node));
        verify(metadata).fdp(same(context), same(fdp));
        verifyNoMoreInteractions(discovery, metadata);
    }

    @Test
    void rejectsMissingCommandWithoutCallingAnyTool() {
        assertThatThrownBy(() -> adapter.execute(ToolCallContext.readOnly(null), null))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(discovery, metadata);
    }

    @Test
    void preservesToolFailureForRuntimeHandling() {
        var context = ToolCallContext.readOnly(null);
        var failure = new IllegalArgumentException("Invalid scope");
        when(discovery.projects(null)).thenThrow(failure);
        assertThatThrownBy(() -> adapter.execute(context, new Projects())).isSameAs(failure);
        verify(discovery).projects(null);
        verifyNoMoreInteractions(discovery, metadata);
    }
}
