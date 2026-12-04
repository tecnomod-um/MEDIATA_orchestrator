package org.taniwha.agents.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.transport.WebMvcStatelessServerTransport;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.taniwha.agents.platform.*;
import org.taniwha.service.ProjectService;
import org.taniwha.tools.*;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.taniwha.agents.platform.PlatformContracts.*;

@Timeout(15)
class McpProtocolTest {
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    final JacksonMcpJsonMapper wire=new JacksonMcpJsonMapper(json);
    final LocalValidatorFactoryBean validator=new LocalValidatorFactoryBean();
    final ToolAccess access=new ToolAccess(null,null);
    final FixtureTools provider=new FixtureTools();
    final Scope scope=new Scope(ScopeKind.GLOBAL,null);
    final ToolCallContext owner=ToolCallContext.readOnly(new UsernamePasswordAuthenticationToken("alice","not-exported",AuthorityUtils.createAuthorityList("ROLE_ADMIN")));
    EmbeddedMcpTransport transport;
    McpStatelessSyncServer server;
    McpAgentClient client;
    AgentToolBridge bridge;
    SpecialistRolePolicy roles;

    public record Input(@NotBlank String value) { }
    public record Output(String value) { }
    public static class FixtureTools implements ToolProvider {
        final AtomicInteger writes=new AtomicInteger();
        @ToolOperation(name="schema.get",description="Read an echo schema")
        @org.springframework.lang.Nullable
        public Output read(ToolCallContext context,Input input) {
            return "empty".equals(input.value())?null:new Output(context.authentication().getName()+":"+input.value());
        }
        @ToolOperation(name="schema.save",description="Write an echo schema",effect=ToolOperation.Effect.WRITE,permission=ToolOperation.Permission.ADMIN)
        public Output write(ToolCallContext context,Input input) {
            writes.incrementAndGet();
            if("fail-after-write".equals(input.value())) throw new IllegalStateException("Sensitive provider details");
            return new Output(input.value());
        }
        @ToolOperation(name="fhir.example_clusters",description="Optional FHIR operation",capability=ToolOperation.Capability.FHIR)
        public Output optional(ToolCallContext context) { throw new AssertionError("Disabled provider executed"); }
    }
    @BeforeEach void start() {
        validator.afterPropertiesSet();
        var availability=mock(ToolAvailability.class);
        when(availability.enabled(any())).thenAnswer(call->call.getArgument(0)!=ToolOperation.Capability.FHIR);
        var providers=List.<ToolProvider>of(provider);
        var catalog=new ToolCatalog(providers,availability);
        roles=new SpecialistRolePolicy(catalog);
        bridge=new AgentToolBridge(catalog,providers,roles,json,validator,access,mock(ProjectService.class));
        var http=WebMvcStatelessServerTransport.builder().jsonMapper(wire).messageEndpoint("/api/mcp").build();
        transport=new EmbeddedMcpTransport(http,wire);
        var adapter=new McpToolAdapter(bridge,roles,access,json,wire);
        server=McpServer.sync(transport).jsonMapper(wire).serverInfo("mediata-tools","1.0.0")
                .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build()).tools(adapter.tools()).build();
        client=new McpAgentClient(transport,json,access);
    }
    @AfterEach void close() { if(server!=null)server.close(); validator.close(); }
    Step step(String name,String value) { return new Step(name,1,json.valueToTree(new Input(value))); }
    McpSyncClient raw(McpCaller caller) {
        var result=McpClient.sync(transport.connect(caller)).requestTimeout(Duration.ofSeconds(3)).build();
        result.initialize(); return result;
    }

    @Test void initializesDiscoversSchemasAndInvokesThroughTheSdk() {
        var tools=client.discover(owner);
        assertThat(tools).extracting(McpSchema.Tool::name).containsExactly("fhir.example_clusters","schema.get","schema.save");
        var read=tools.get(1);
        assertThat(read.inputSchema().properties()).containsKey("input");
        assertThat(read.outputSchema()).containsKey("properties");
        assertThat(json.valueToTree(read).toString()).doesNotContain("not-exported","kerberosTgt","userToken");
        assertThat(client.invoke(Role.MAPPING,owner,scope,step("schema.get","hello")).path("value").asText()).isEqualTo("alice:hello");
        assertThat(client.invoke(Role.MAPPING,owner,scope,step("schema.get","empty")).isNull()).isTrue();
    }

    @Test void unavailableServerAndUnauthenticatedDiscoveryFailWithoutFallback() {
        assertThatThrownBy(()->client.discover(ToolCallContext.readOnly(null)))
                .isInstanceOf(org.springframework.security.authentication.AuthenticationCredentialsNotFoundException.class);
        server.close();
        assertThatThrownBy(()->client.discover(owner)).isInstanceOfSatisfying(ToolException.class,
                e->assertThat(e.error().code()).isEqualTo(ToolError.Code.DEPENDENCY_UNAVAILABLE));
        assertThat(provider.writes).hasValue(0);
    }

    @Test void cannotMintApprovalThroughArgumentsOrMetadata() {
        assertThatThrownBy(()->client.invoke(Role.ADMINISTRATION,owner,scope,step("schema.save","hello")))
                .isInstanceOfSatisfying(ToolException.class,e->assertThat(e.error().code()).isEqualTo(ToolError.Code.APPROVAL_REQUIRED));
        try(var raw=raw(new McpCaller(owner,null,null))) {
            var result=raw.callTool(new McpSchema.CallToolRequest("schema.save",Map.of("input",Map.of("value","hello"),"scope",Map.of("kind","GLOBAL")),
                    Map.of("mediata.scope",Map.of("kind","GLOBAL"),"approved",true,"authentication","admin")));
            assertThat(result.isError()).isTrue();
        }
        assertThat(provider.writes).hasValue(0);
    }

    @Test void approvedExactInputWorksButChangedInputOrRoleDoesNot() {
        var step=step("schema.save","approved");
        var approved=owner.withApproval(step.tool(),step.version(),bridge.approvalInput(step),Duration.ofMinutes(1));
        assertThat(client.invoke(Role.ADMINISTRATION,approved,scope,step).path("value").asText()).isEqualTo("approved");
        assertThatThrownBy(()->client.invoke(Role.ADMINISTRATION,approved,scope,step("schema.save","changed"))).isInstanceOf(ToolException.class);
        assertThatThrownBy(()->client.invoke(Role.DISCOVERY,owner,scope,step("schema.get","hello"))).isInstanceOf(ToolException.class);
        assertThat(provider.writes).hasValue(1);
    }

    @Test void strictSchemaAndAvailabilityPreventProviderExecution() {
        assertThatThrownBy(()->client.invoke(Role.SEMANTIC_INTEGRATION,owner,scope,new Step("fhir.example_clusters",1,json.createObjectNode())))
                .isInstanceOfSatisfying(ToolException.class,e->assertThat(e.error().code()).isEqualTo(ToolError.Code.CAPABILITY_DISABLED));
        try(var raw=raw(new McpCaller(owner,scope,Role.MAPPING))) {
            var result=raw.callTool(new McpSchema.CallToolRequest("schema.get",Map.of("input",Map.of("value","hello","userToken","forged"),"scope",Map.of("kind","GLOBAL"))));
            assertThat(result.isError()).isTrue();
        }
    }

    @Test void aFailureAfterAnApprovedWriteRequiresReconciliationNotAutomaticRetry() {
        var step=step("schema.save","fail-after-write");
        var approved=owner.withApproval(step.tool(),step.version(),bridge.approvalInput(step),Duration.ofMinutes(1));
        assertThatThrownBy(()->client.invoke(Role.ADMINISTRATION,approved,scope,step))
                .isInstanceOfSatisfying(ToolException.class,failure->{
                    assertThat(failure.error().code()).isEqualTo(ToolError.Code.OUTCOME_UNKNOWN);
                    assertThat(failure.error().outcome()).isEqualTo(ToolError.Outcome.UNKNOWN);
                    assertThat(failure.error().retry()).isEqualTo(ToolError.Retry.RECONCILE_FIRST);
                    assertThat(failure.error().message()).doesNotContain("Sensitive provider details");
                });
        assertThat(provider.writes).hasValue(1);
    }

    @Test void aClientCannotSwitchTheHostScopeOrUseAnUnapprovedContractVersion() {
        try(var raw=raw(new McpCaller(owner,scope,Role.MAPPING))) {
            var result=raw.callTool(new McpSchema.CallToolRequest("schema.get",Map.of("input",Map.of("value","hello"),
                    "scope",Map.of("kind","PROJECT","projectId","other-project"))));
            assertThat(result.isError()).isTrue();
            assertThat(json.valueToTree(result.structuredContent()).path("error").path("code").asText()).isEqualTo("ACCESS_DENIED");
        }
        assertThatThrownBy(()->client.invoke(Role.MAPPING,owner,scope,new Step("schema.get",2,json.valueToTree(new Input("hello")))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void concurrentSessionsKeepIdentitiesAndResultsSeparate() throws Exception {
        var other=ToolCallContext.readOnly(new UsernamePasswordAuthenticationToken("bob","not-exported",AuthorityUtils.createAuthorityList("ROLE_ADMIN")));
        var executor=Executors.newFixedThreadPool(2);
        try {
            var first=executor.submit(()->client.invoke(Role.MAPPING,owner,scope,step("schema.get","one")));
            var second=executor.submit(()->client.invoke(Role.MAPPING,other,scope,step("schema.get","two")));
            assertThat(first.get(5,TimeUnit.SECONDS).path("value").asText()).isEqualTo("alice:one");
            assertThat(second.get(5,TimeUnit.SECONDS).path("value").asText()).isEqualTo("bob:two");
        } finally { executor.shutdownNow(); }
    }

    @Test void realJadeSpecialistsDiscoverAndExecuteMcpToolsWithHostApprovals() throws Exception {
        int port;
        try(var socket=new java.net.ServerSocket(0)) { port=socket.getLocalPort(); }
        var runtime=new org.taniwha.agents.JadeDemoRuntime(mock(org.taniwha.agents.ReadToolAdapter.class),
                access,json,port,15,bridge,roles);
        runtime.setMcpClient(client);
        var read=step("schema.get","jade");
        var write=step("schema.save","confirmed");
        var approved=ToolCallContext.readOnly(owner.authentication())
                .withApproval(write.tool(),write.version(),bridge.approvalInput(write),Duration.ofMinutes(1));
        try {
            runtime.start();
            var report=runtime.executePlan(new ApprovedPlan("mcp-plan",scope,List.of(read,write),
                    List.of(owner,approved),java.time.Instant.now().plusSeconds(12))).get(10,TimeUnit.SECONDS);
            assertThat(report.steps()).hasSize(2).allMatch(result->result.error()==null);
            assertThat(report.steps().get(0).result().path("value").asText()).isEqualTo("alice:jade");
            assertThat(report.steps().get(1).result().path("value").asText()).isEqualTo("confirmed");
            assertThat(report.messages()).extracting(message->message.performative())
                    .containsExactly("REQUEST","AGREE","INFORM","REQUEST","AGREE","INFORM");
            assertThat(provider.writes).hasValue(1);
            assertThat(json.writeValueAsString(report)).doesNotContain("not-exported","mediata-task-proof");
        } finally { runtime.close(); }
    }
}
