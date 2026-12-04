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
    private final SummaryToolAdapter summaries;
    private org.taniwha.agents.mcp.McpAgentClient mcp;

    @org.springframework.beans.factory.annotation.Autowired(required=false)
    public void setMcpClient(org.taniwha.agents.mcp.McpAgentClient mcp) { this.mcp=mcp; }

    public ReadToolAdapter(DiscoveryTools discovery, NodeMetadataTools metadata, ObjectMapper mapper) {
        this(discovery,metadata,mapper,null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ReadToolAdapter(DiscoveryTools discovery, NodeMetadataTools metadata, ObjectMapper mapper, SummaryToolAdapter summaries) {
        this.discovery = discovery;
        this.metadata = metadata;
        this.mapper = mapper;
        this.summaries = summaries;
    }

    public JsonNode execute(ToolCallContext context, Command command) {
        if(mcp!=null && mcp.discover(context).stream().noneMatch(tool->tool.name().equals(command.toolName())))
            throw new org.taniwha.tools.ToolException(org.taniwha.tools.ToolError.Code.DEPENDENCY_UNAVAILABLE,
                    "Required tool was not discovered through MCP",org.taniwha.tools.ToolError.Retry.NEVER,
                    org.taniwha.tools.ToolError.Outcome.NOT_STARTED);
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
        } else if (command instanceof SummaryProfile || command instanceof SummaryFilter) {
            if (summaries == null) throw new IllegalStateException("Summary computation is unavailable");
            try { return summaries.execute(context,command); }
            catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new org.taniwha.tools.ToolException(org.taniwha.tools.ToolError.Code.TIMEOUT,
                        "Summary observation stopped",org.taniwha.tools.ToolError.Retry.NEVER,
                        org.taniwha.tools.ToolError.Outcome.IN_PROGRESS);
            }
        } else {
            throw new IllegalArgumentException("A supported read-only command is required");
        }
        return mapper.valueToTree(result);
    }
}
