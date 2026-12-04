package org.taniwha.agents.mcp;

import org.taniwha.agents.platform.PlatformContracts.Role;
import org.taniwha.agents.platform.PlatformContracts.Scope;
import org.taniwha.tools.ToolCallContext;

/** Host-created identity; never accepted from JSON arguments or MCP request metadata. */
@com.fasterxml.jackson.annotation.JsonIgnoreType
public record McpCaller(ToolCallContext context, Scope scope, Role role) {
    static final String KEY = McpCaller.class.getName();
    public McpCaller {
        java.util.Objects.requireNonNull(context);
    }
}
