package org.taniwha.agents;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.taniwha.agents.AgentContracts.*;
import org.taniwha.dto.SystemCapabilitiesDTO;
import org.taniwha.tools.DiscoveryTools;
import org.taniwha.tools.NodeMetadataTools;
import org.taniwha.tools.ToolError;
import org.taniwha.tools.dto.DiscoveryToolContracts.ProjectSummary;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AgentDemoControllerTest {
    private final JadeDemoRuntime runtime = mock(JadeDemoRuntime.class);
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    @Test
    void delegatesAuthenticatedPrincipalNotBodyIdentityAndReturnsCredentialFreeReport() throws Exception {
        var caller = UsernamePasswordAuthenticationToken.authenticated("alice", "principal-secret", List.of());
        var request = new InspectionRequest("project-1", 1);
        var error = new ToolError(ToolError.Code.TIMEOUT, "Timed out", ToolError.Retry.SAFE_TO_RETRY,
                ToolError.Outcome.NOT_STARTED, "diagnostic-1");
        var report = new InspectionReport("conversation-1", RunState.PARTIAL,
                new SystemCapabilitiesDTO(true, false),
                List.of(new ProjectSummary("project-1", "Project", "Description")),
                List.of(new NodeCheck("node-1", "Node", true, false)),
                List.of(new StepFailure("nodes.fdp_metadata", "node-1", error)),
                List.of(new MessageTrace("inspector", "gateway", "REQUEST", "conversation-1",
                        "reply-1", null, "nodes.metadata", Instant.parse("2026-12-01T00:00:00Z"))));
        when(runtime.inspect(same(caller), eq(request))).thenReturn(CompletableFuture.completedFuture(report));
        var mvc = MockMvcBuilders.standaloneSetup(new AgentDemoController(runtime))
                .setMessageConverters(new MappingJackson2HttpMessageConverter(json)).build();

        var pending = mvc.perform(post("/api/agents/demo/inspect").principal(caller)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":" project-1 ","username":"mallory","userId":"admin",
                                 "authentication":{"name":"mallory"},"authorities":["ROLE_ADMIN"],
                                 "userToken":"body-token","kerberosTgt":"body-tgt"}
                                """))
                .andExpect(request().asyncStarted()).andReturn();
        var response = mvc.perform(asyncDispatch(pending)).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)).andReturn();
        var body = json.readTree(response.getResponse().getContentAsString());
        assertThat(body.properties()).extracting(entry -> entry.getKey()).containsExactlyInAnyOrder(
                "conversationId", "state", "capabilities", "projects", "nodes", "failures", "messages");
        assertThat(body).isEqualTo(json.readTree("""
                {"conversationId":"conversation-1","state":"PARTIAL",
                 "capabilities":{"semanticIntegration":true,"hl7fhir":false},
                 "projects":[{"id":"project-1","name":"Project","description":"Description"}],
                 "nodes":[{"nodeId":"node-1","name":"Node","metadataAvailable":true,"fdpAvailable":false}],
                 "failures":[{"operation":"nodes.fdp_metadata","nodeId":"node-1",
                   "error":{"code":"TIMEOUT","message":"Timed out","retry":"SAFE_TO_RETRY",
                            "outcome":"NOT_STARTED","diagnosticId":"diagnostic-1"}}],
                 "messages":[{"sender":"inspector","receiver":"gateway","performative":"REQUEST",
                   "conversationId":"conversation-1","replyWith":"reply-1","inReplyTo":null,
                   "operation":"nodes.metadata","timestamp":"2026-12-01T00:00:00Z"}]}
                """));
        assertThat(body.toString()).doesNotContain("principal-secret", "body-token", "body-tgt",
                "mallory", "authorities", "credentials", "userToken", "kerberosTgt", "authentication");
        verify(runtime).inspect(same(caller), eq(request));
        verifyNoMoreInteractions(runtime);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 4})
    void invalidBoundsNeverReachRuntime(int maxNodes) throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new AgentDemoController(runtime)).build();
        mvc.perform(post("/api/agents/demo/inspect")
                        .principal(UsernamePasswordAuthenticationToken.authenticated("alice", null, List.of()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"maxNodes\":" + maxNodes + "}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(runtime);
    }

    @Test
    void controllerAndAdapterAreAbsentWhenFlagIsMissingOrFalse() {
        var runner = contextRunner();
        runner.run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(AgentDemoController.class)
                    .doesNotHaveBean(ReadToolAdapter.class);
        });
        runner.withPropertyValues("mediata.agents.enabled=false").run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(AgentDemoController.class)
                    .doesNotHaveBean(ReadToolAdapter.class);
        });
        runner.withPropertyValues("mediata.agents.enabled=true").run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(AgentDemoController.class)
                    .hasSingleBean(ReadToolAdapter.class);
        });
    }

    private ApplicationContextRunner contextRunner() {
        return new ApplicationContextRunner()
                .withBean(JadeDemoRuntime.class, () -> runtime)
                .withBean(DiscoveryTools.class, () -> mock(DiscoveryTools.class))
                .withBean(NodeMetadataTools.class, () -> mock(NodeMetadataTools.class))
                .withBean(SummaryToolAdapter.class, () -> mock(SummaryToolAdapter.class))
                .withBean(ObjectMapper.class, () -> json)
                .withUserConfiguration(AgentDemoController.class, ReadToolAdapter.class);
    }
}
