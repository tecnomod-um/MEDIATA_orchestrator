package org.taniwha.agents.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.taniwha.agents.platform.PlatformContracts.*;
import org.taniwha.tools.*;

import java.time.Duration;
import java.util.List;
import java.util.Map;

public final class McpAgentClient {
    private final EmbeddedMcpTransport transport;
    private final ObjectMapper json;
    private final ToolAccess access;
    public McpAgentClient(EmbeddedMcpTransport transport,ObjectMapper json,ToolAccess access) {
        this.transport=transport; this.json=json; this.access=access;
    }

    private McpSyncClient open(McpCaller caller) {
        access.requireUser(caller.context().authentication());
        var client=McpClient.sync(transport.connect(caller)).requestTimeout(Duration.ofSeconds(25))
                .initializationTimeout(Duration.ofSeconds(5)).clientInfo(new McpSchema.Implementation("mediata-jade","1.0.0")).build();
        try {
            var initialized=client.initialize();
            if(!"mediata-tools".equals(initialized.serverInfo().name()) || initialized.capabilities().tools()==null)
                throw new IllegalStateException("Expected MEDIATA MCP tools capability");
            return client;
        } catch(RuntimeException failure) { client.close(); throw unavailable(false,false); }
    }

    public List<McpSchema.Tool> discover(ToolCallContext context) {
        try(var client=open(new McpCaller(context,null,null))) { return client.listTools().tools(); }
        catch(ToolException failure) { throw failure; }
        catch(org.springframework.security.core.AuthenticationException failure) { throw failure; }
        catch(RuntimeException failure) { throw unavailable(false,false); }
    }

    public JsonNode invoke(Role role,ToolCallContext context,Scope scope,Step step) {
        boolean submitted=false, mutation=false;
        try(var client=open(new McpCaller(context,scope,role))) {
            var tool=client.listTools().tools().stream().filter(t->t.name().equals(step.tool())).findFirst()
                    .orElseThrow(()->new ToolException(ToolError.Code.DEPENDENCY_UNAVAILABLE,"Tool not advertised by MCP",
                            ToolError.Retry.NEVER,ToolError.Outcome.NOT_STARTED));
            if(!Boolean.TRUE.equals(tool.meta().get("mediata.enabled")))
                throw new ToolException(ToolError.Code.CAPABILITY_DISABLED,"MCP capability disabled",
                        ToolError.Retry.NEVER,ToolError.Outcome.NOT_STARTED);
            if(((Number)tool.meta().get("mediata.contractVersion")).intValue()!=step.version())
                throw new IllegalArgumentException("MCP contract version mismatch");
            mutation=List.of("WRITE","START_PROCESSING").contains(tool.meta().get("mediata.effect"));
            submitted=true;
            var result=client.callTool(new McpSchema.CallToolRequest(step.tool(),Map.of("input",step.input(),"scope",json.valueToTree(scope))));
            var content=json.valueToTree(result.structuredContent());
            if(Boolean.TRUE.equals(result.isError())) {
                if(!content.has("error")) throw new ToolException(ToolError.Code.INVALID_DEPENDENCY_RESPONSE,
                        "MCP returned an error without a structured MEDIATA outcome",
                        mutation?ToolError.Retry.RECONCILE_FIRST:ToolError.Retry.NEVER,
                        mutation?ToolError.Outcome.UNKNOWN:ToolError.Outcome.NOT_STARTED);
                var error=json.convertValue(content.path("error"),ToolError.class);
                throw new ToolException(error);
            }
            if(!content.has("result")) throw new ToolException(ToolError.Code.INVALID_DEPENDENCY_RESPONSE,
                    "MCP result is missing",ToolError.Retry.NEVER,ToolError.Outcome.UNKNOWN);
            return content.get("result");
        }
        catch(ToolException failure) { throw failure; }
        catch(org.springframework.security.core.AuthenticationException failure) { throw failure; }
        catch(IllegalArgumentException failure) { throw failure; }
        catch(RuntimeException failure) { throw unavailable(submitted,mutation); }
    }

    private ToolException unavailable(boolean submitted,boolean mutation) {
        return new ToolException(ToolError.Code.DEPENDENCY_UNAVAILABLE,"The MEDIATA MCP connection failed",
                submitted && mutation?ToolError.Retry.RECONCILE_FIRST:ToolError.Retry.SAFE_TO_RETRY,
                submitted && mutation?ToolError.Outcome.UNKNOWN:ToolError.Outcome.NOT_STARTED);
    }
}
