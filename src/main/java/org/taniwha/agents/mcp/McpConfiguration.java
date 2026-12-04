package org.taniwha.agents.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.transport.WebMvcStatelessServerTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;
import org.taniwha.agents.platform.AgentToolBridge;
import org.taniwha.agents.platform.SpecialistRolePolicy;
import org.taniwha.tools.ToolAccess;
import org.taniwha.tools.ToolCallContext;

import java.util.Map;
import java.util.Set;

@Configuration
@ConditionalOnExpression("${mediata.agents.enabled:false} && ${mediata.mcp.enabled:true}")
public class McpConfiguration {
    @Bean McpJsonMapper mcpJsonMapper(ObjectMapper json) {
        return new io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper(json.copy());
    }

    @Bean WebMvcStatelessServerTransport mcpHttpTransport(McpJsonMapper json,
            @org.springframework.beans.factory.annotation.Qualifier("corsConfigurationSource") CorsConfigurationSource cors) {
        if(!(cors instanceof org.springframework.web.cors.UrlBasedCorsConfigurationSource sources))
            throw new IllegalStateException("MCP requires the configured origin allowlist");
        var origins=sources.getCorsConfigurations().values().stream()
                .flatMap(config->config.getAllowedOrigins()==null?java.util.stream.Stream.<String>empty():config.getAllowedOrigins().stream())
                .distinct().toList();
        return WebMvcStatelessServerTransport.builder().jsonMapper(json).messageEndpoint("/api/mcp")
                .securityValidator(io.modelcontextprotocol.server.transport.DefaultServerTransportSecurityValidator.builder()
                        .allowedOrigins(origins).build())
                .contextExtractor(request->{
                    String origin=request.headers().firstHeader("Origin");
                    var config=cors.getCorsConfiguration(request.servletRequest());
                    if(origin!=null && (config==null || config.checkOrigin(origin)==null))
                        throw new org.springframework.security.access.AccessDeniedException("MCP origin not allowed");
                    var context=new ToolCallContext(SecurityContextHolder.getContext().getAuthentication(),
                            bearer(request.headers().firstHeader("Authorization")),
                            request.headers().firstHeader("Kerberos-TGT"),Set.of());
                    return McpTransportContext.create(Map.of(McpCaller.KEY,new McpCaller(context,null,null)));
                }).build();
    }

    @Bean EmbeddedMcpTransport embeddedMcpTransport(WebMvcStatelessServerTransport http,McpJsonMapper json) {
        return new EmbeddedMcpTransport(http,json);
    }
    @Bean McpToolAdapter mcpToolAdapter(AgentToolBridge bridge,SpecialistRolePolicy roles,ToolAccess access,
                                       ObjectMapper json,McpJsonMapper wire) {
        return new McpToolAdapter(bridge,roles,access,json,wire);
    }
    @Bean(destroyMethod="close") McpStatelessSyncServer mediataMcpServer(EmbeddedMcpTransport transport,
                                                                         McpToolAdapter adapter,McpJsonMapper json) {
        return McpServer.sync(transport).jsonMapper(json).serverInfo("mediata-tools","1.0.0")
                .immediateExecution(true)
                .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
                .instructions("MEDIATA typed tools. Supply arguments {input: typedInput, scope: "
                        +"{kind: PROJECT, projectId: ...}} or scope {kind: GLOBAL}. Discover enabled capabilities and contract versions. "
                        +"Mutations require host approval through confirmed MEDIATA plans; clients cannot grant approval.")
                .tools(adapter.tools()).build();
    }
    @Bean RouterFunction<ServerResponse> mcpRoutes(WebMvcStatelessServerTransport transport,McpStatelessSyncServer server) {
        return transport.getRouterFunction();
    }
    @Bean McpAgentClient mcpAgentClient(EmbeddedMcpTransport transport,McpStatelessSyncServer server,ObjectMapper json,ToolAccess access) {
        return new McpAgentClient(transport,json,access);
    }
    private static String bearer(String header) {
        return header!=null && header.startsWith("Bearer ")?header.substring(7):null;
    }
}
