package org.taniwha.agents;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.taniwha.exception.GlobalExceptionHandler;
import org.taniwha.tools.ToolAccess;

import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.taniwha.agents.AgentActionContracts.*;

class AgentActionsControllerTest {
    @SuppressWarnings("unchecked")
    private final ObjectProvider<AgentInspectionService> provider = mock(ObjectProvider.class);
    private final AgentInspectionService service = mock(AgentInspectionService.class);
    private final UsernamePasswordAuthenticationToken caller =
            UsernamePasswordAuthenticationToken.authenticated("alice", "principal-secret", List.of());
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
                    new AgentActionsController(provider, new ToolAccess(null, null)))
            .setControllerAdvice(new GlobalExceptionHandler())
            .setMessageConverters(new org.springframework.http.converter.StringHttpMessageConverter(),
                    new MappingJackson2HttpMessageConverter(json)).build();

    @Test
    void disabledCatalogueIsEmptyAndEveryExecutionEndpointReturnsUnavailable() throws Exception {
        mvc.perform(get("/api/agents/actions").principal(caller))
                .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.actions").isEmpty());
        mvc.perform(post("/api/agents/inspections").principal(caller)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"projectId\":\"project-1\"}"))
                .andExpect(status().isServiceUnavailable()).andExpect(content().string("Agent actions are disabled"));
        mvc.perform(get("/api/agents/inspections/id").principal(caller))
                .andExpect(status().isServiceUnavailable());
        mvc.perform(delete("/api/agents/inspections/id").principal(caller))
                .andExpect(status().isServiceUnavailable());
        verifyNoInteractions(service);
    }

    @Test
    void enabledCatalogueDescribesReadOnlyBoundedAction() throws Exception {
        when(provider.getIfAvailable()).thenReturn(service);
        mvc.perform(get("/api/agents/actions").principal(caller))
                .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.actions.length()").value(2))
                .andExpect(jsonPath("$.actions[0].id").value("inspect-project"))
                .andExpect(jsonPath("$.actions[0].readOnly").value(true))
                .andExpect(jsonPath("$.actions[0].maxNodes").value(3))
                .andExpect(jsonPath("$.actions[0].effect").value("READ"))
                .andExpect(jsonPath("$.actions[1].effect").value("COMPUTE"));
        verifyNoInteractions(service);
    }

    @Test
    void requiresAuthenticationBeforeLookingUpServiceOnAllEndpoints() throws Exception {
        mvc.perform(get("/api/agents/actions")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/agents/inspections").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"projectId\":\"project-1\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/agents/inspections/id")).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/agents/inspections/id")).andExpect(status().isUnauthorized());
        verifyNoInteractions(provider, service);
    }

    @Test
    void routesSubmissionPollingAndCancellationUsingTrustedPrincipalOnly() throws Exception {
        when(provider.getIfAvailable()).thenReturn(service);
        var inspection = new Inspection("execution-1", "inspect-project", "project-1", State.RUNNING,
                Instant.parse("2026-12-01T00:00:00Z"), null, null, null);
        when(service.start(same(caller), eq(new Submission("project-1", 3)))).thenReturn(inspection);
        when(service.get(caller, "execution-1")).thenReturn(inspection);
        when(service.cancel(caller, "execution-1")).thenReturn(inspection);
        mvc.perform(post("/api/agents/inspections").principal(caller).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"projectId":" project-1 ","username":"mallory","owner":"admin",
                                 "userToken":"body-secret","authentication":{"name":"mallory"}}
                                """))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.id").value("execution-1"))
                .andExpect(jsonPath("$.state").value("RUNNING"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("secret"))));
        mvc.perform(get("/api/agents/inspections/execution-1").principal(caller))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value("execution-1"));
        mvc.perform(delete("/api/agents/inspections/execution-1").principal(caller))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value("execution-1"));
        verify(service).start(same(caller), eq(new Submission("project-1", 3)));
        verify(service).get(same(caller), eq("execution-1"));
        verify(service).cancel(same(caller), eq("execution-1"));
        verifyNoMoreInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"projectId\":null}", "{\"projectId\":\" \"}",
            "{\"projectId\":\"p\",\"maxNodes\":0}", "{\"projectId\":\"p\",\"maxNodes\":4}",
            "{\"projectId\":\"p\",\"maxNodes\":-1}", "{\"projectId\":\"p\",\"maxNodes\":\"invalid\"}"})
    void invalidRequestsNeverReachService(String body) throws Exception {
        mvc.perform(post("/api/agents/inspections").principal(caller)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(provider, service);
    }

    @Test
    void rejectsOverlongProjectId() throws Exception {
        mvc.perform(post("/api/agents/inspections").principal(caller).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(java.util.Map.of("projectId", "p".repeat(129)))))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(provider, service);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3})
    void acceptsInclusiveBoundsAndMaximumLengthProjectId(int maxNodes) throws Exception {
        when(provider.getIfAvailable()).thenReturn(service);
        var project = "p".repeat(128);
        mvc.perform(post("/api/agents/inspections").principal(caller).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(java.util.Map.of("projectId", project, "maxNodes", maxNodes))))
                .andExpect(status().isAccepted());
        verify(service).start(same(caller), eq(new Submission(project, maxNodes)));
    }
}
