package org.taniwha.agents.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.security.access.AccessDeniedException;
import org.taniwha.agents.platform.AgentToolBridge;
import org.taniwha.agents.platform.PlatformContracts.*;
import org.taniwha.agents.platform.SpecialistRolePolicy;
import org.taniwha.tools.*;

import java.util.List;
import java.util.Map;

public final class McpToolAdapter {
    private final AgentToolBridge bridge;
    private final SpecialistRolePolicy roles;
    private final ToolAccess access;
    private final ObjectMapper json;
    private final McpJsonMapper wire;

    public McpToolAdapter(AgentToolBridge bridge, SpecialistRolePolicy roles, ToolAccess access,
                          ObjectMapper json, McpJsonMapper wire) {
        this.bridge=bridge; this.roles=roles; this.access=access; this.json=json; this.wire=wire;
    }

    public List<SyncToolSpecification> tools() {
        return bridge.catalogue().stream().map(descriptor -> {
            boolean read=!mutation(descriptor);
            var tool=McpSchema.Tool.builder().name(descriptor.name()).description(descriptor.description())
                    .inputSchema(wire,envelope("input",descriptor.inputSchema()).toString())
                    .outputSchema(wire,envelope("result",descriptor.outputSchema()).toString())
                    .annotations(new McpSchema.ToolAnnotations(descriptor.name(),read,!read,read,true,false))
                    .meta(Map.of("mediata.contractVersion",descriptor.contractVersion(),
                            "mediata.enabled",descriptor.enabled(),"mediata.permission",descriptor.permission().name(),
                            "mediata.effect",descriptor.effect().name(),"mediata.execution",descriptor.execution().name(),
                            "mediata.role",roles.roleFor(descriptor.name()).name()))
                    .build();
            return new SyncToolSpecification(tool,(context,request)->call(context,request,descriptor));
        }).toList();
    }

    private ObjectNode envelope(String property,JsonNode typed) {
        var root=json.createObjectNode().put("type","object").put("additionalProperties",false);
        JsonNode contract=typed.deepCopy();
        if(contract instanceof ObjectNode object) {
            var defs=object.remove("$defs"); if(defs!=null) root.set("$defs",defs);
            object.remove("$schema");
        }
        root.putObject("properties").set(property,contract);
        root.putArray("required").add(property);
        if("input".equals(property)) {
            var scope=json.createObjectNode();
            var alternatives=scope.putArray("oneOf");
            for(var kind:ScopeKind.values()) {
                var option=alternatives.addObject().put("type","object").put("additionalProperties",false);
                var properties=option.putObject("properties");
                properties.putObject("kind").put("type","string").put("const",kind.name());
                var required=option.putArray("required").add("kind");
                if(kind==ScopeKind.PROJECT) {
                    properties.putObject("projectId").put("type","string").put("minLength",1).put("maxLength",200)
                            .put("pattern","^[A-Za-z0-9_-][A-Za-z0-9_.-]{0,199}$");
                    required.add("projectId");
                } else properties.putObject("projectId").put("type","null");
            }
            ((ObjectNode)root.get("properties")).set("scope",scope);
            root.withArray("required").add("scope");
        }
        return root;
    }

    private McpSchema.CallToolResult call(McpTransportContext transport,McpSchema.CallToolRequest request,
                                           ToolCatalog.Descriptor descriptor) {
        boolean mutation=mutation(descriptor);
        boolean started=false;
        try {
            if(!(transport.get(McpCaller.KEY) instanceof McpCaller caller))
                throw new org.springframework.security.authentication.AuthenticationCredentialsNotFoundException("Authentication required");
            access.requireUser(caller.context().authentication());
            if(request.arguments()==null || !request.arguments().keySet().equals(java.util.Set.of("input","scope")))
                throw new IllegalArgumentException("A typed input and scope are required");
            JsonNode input=json.valueToTree(request.arguments().get("input"));
            var step=new Step(descriptor.name(),descriptor.contractVersion(),input);
            Scope scope;
            try {
                scope=json.readerFor(Scope.class).with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                        com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
                        .readValue(json.writeValueAsBytes(request.arguments().get("scope")));
            } catch(java.io.IOException invalid) { throw new IllegalArgumentException("Invalid scope",invalid); }
            if(scope==null) throw new IllegalArgumentException("Scope is required");
            if(caller.scope()!=null && !caller.scope().equals(scope))
                throw new AccessDeniedException("Scope must match the host-approved plan");
            if(caller.role()!=null && roles.roleFor(step.tool())!=caller.role())
                throw new AccessDeniedException("Tool is not assigned to this specialist");
            bridge.preflight(caller.context(),scope,step);
            if(mutation) {
                try { caller.context().requireApproval(step.tool(),step.version(),bridge.approvalInput(step)); }
                catch(AccessDeniedException denied) { throw new ToolException(ToolError.Code.APPROVAL_REQUIRED,
                        "Run data-changing tools through a confirmed MEDIATA plan",ToolError.Retry.NEVER,ToolError.Outcome.NOT_STARTED); }
            }
            Role role=caller.role()==null?roles.roleFor(step.tool()):caller.role();
            started=true;
            var result=bridge.invoke(role,caller.context(),scope,step);
            var structured=json.createObjectNode().set("result",result);
            return McpSchema.CallToolResult.builder().structuredContent(structured)
                    .addTextContent(structured.toString()).isError(false).build();
        } catch(Exception failure) {
            var classified=ToolErrors.classify(failure,started && mutation).error();
            var safe=new ToolError(classified.code(),"MCP tool invocation failed: "+classified.code(),
                    classified.retry(),classified.outcome(),classified.diagnosticId());
            var structured=json.createObjectNode().set("error",json.valueToTree(safe));
            return McpSchema.CallToolResult.builder().structuredContent(structured)
                    .addTextContent(structured.toString()).isError(true).build();
        }
    }

    private static boolean mutation(ToolCatalog.Descriptor descriptor) {
        return descriptor.effect()==ToolOperation.Effect.WRITE || descriptor.effect()==ToolOperation.Effect.START_PROCESSING;
    }
}
