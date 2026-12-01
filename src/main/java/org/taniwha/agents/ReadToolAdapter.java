package org.taniwha.agents;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.taniwha.agents.AgentContracts.*;
import org.taniwha.tools.DiscoveryTools;
import org.taniwha.tools.NodeMetadataTools;
import org.taniwha.tools.ToolCallContext;

@Component
@ConditionalOnProperty(name = "mediata.agents.enabled", havingValue = "true")
public class ReadToolAdapter {
    private final DiscoveryTools discovery;
    private final NodeMetadataTools metadata;
    private final ObjectMapper mapper;

    public ReadToolAdapter(DiscoveryTools discovery, NodeMetadataTools metadata, ObjectMapper mapper) {
        this.discovery = discovery;
        this.metadata = metadata;
        this.mapper = mapper;
    }

    public JsonNode execute(ToolCallContext context, Command command) {
        Object result;
        if (command instanceof Capabilities) {
            result = discovery.capabilities(context.authentication());
        } else if (command instanceof Projects) {
            result = discovery.projects(context.authentication());
        } else if (command instanceof ListNodes request) {
            result = discovery.nodes(context.authentication(), request.query());
        } else if (command instanceof Metadata request) {
            result = metadata.metadata(context, request.node());
        } else if (command instanceof Fdp request) {
            result = metadata.fdp(context, request.query());
        } else {
            throw new IllegalArgumentException("A supported read-only command is required");
        }
        return mapper.valueToTree(result);
    }
}
