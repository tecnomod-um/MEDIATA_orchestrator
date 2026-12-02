package org.taniwha.agents.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.taniwha.exception.GlobalExceptionHandler;
import org.taniwha.tools.ToolAccess;

import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AgentPlanControllerTest {
    @SuppressWarnings("unchecked")
    private final ObjectProvider<AgentPlanService> provider = mock(ObjectProvider.class);
    private final AgentPlanService service = mock(AgentPlanService.class);
    private final UsernamePasswordAuthenticationToken caller = UsernamePasswordAuthenticationToken.authenticated("alice", "secret", List.of());
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new AgentPlanController(provider, new ToolAccess(null, null)))
            .setControllerAdvice(new GlobalExceptionHandler())
            .setMessageConverters(new MappingJackson2HttpMessageConverter(new ObjectMapper().findAndRegisterModules()
                    .disable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)))
            .build();
    private static final String PLAN = """
            {"scope":{"kind":"PROJECT","projectId":"p"},"steps":[{"tool":"test.read","version":1,"input":{}}]}
            """;
    private static final String FINGERPRINT = "a".repeat(64);

    @Test
    void everyEndpointAuthenticatesEvenWhenDisabled() throws Exception {
        mvc.perform(post("/api/agents/plans").contentType(MediaType.APPLICATION_JSON).content(PLAN)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/agents/plans/id/run").contentType(MediaType.APPLICATION_JSON)
                .content("{\"fingerprint\":\"" + FINGERPRINT + "\"}")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/agents/plans/id")).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/agents/plans/id")).andExpect(status().isUnauthorized());
        verifyNoInteractions(provider, service);
    }

    @Test
    void everyDisabledEndpointReturns503IncludingRunWithoutCredentials() throws Exception {
        mvc.perform(post("/api/agents/plans").principal(caller).contentType(MediaType.APPLICATION_JSON).content(PLAN))
                .andExpect(status().isServiceUnavailable());
        mvc.perform(post("/api/agents/plans/id/run").principal(caller).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fingerprint\":\"" + FINGERPRINT + "\"}")).andExpect(status().isServiceUnavailable());
        mvc.perform(get("/api/agents/plans/id").principal(caller)).andExpect(status().isServiceUnavailable());
        mvc.perform(delete("/api/agents/plans/id").principal(caller)).andExpect(status().isServiceUnavailable());
        verifyNoInteractions(service);
    }

    @Test
    void runUsesOnlyHostPrincipalAndStrippedHeaderCredentialsNotBodyGrants() throws Exception {
        when(provider.getIfAvailable()).thenReturn(service);
        mvc.perform(post("/api/agents/plans/id/run").principal(caller).header("Authorization", "Bearer header-jwt")
                        .header("Kerberos-TGT", "header-tgt").contentType(MediaType.APPLICATION_JSON).content("""
                            {"fingerprint":"%s","owner":"admin","userToken":"body-secret",
                             "kerberosTgt":"body-secret","approvals":["*"],"authentication":{"name":"mallory"}}
                            """.formatted(FINGERPRINT)))
                .andExpect(status().isAccepted());
        verify(service).run(same(caller), eq("id"), eq(FINGERPRINT), eq("header-jwt"), eq("header-tgt"));
        mvc.perform(post("/api/agents/plans/id/run").principal(caller).header("Authorization", "Bearer header-jwt")
                .contentType(MediaType.APPLICATION_JSON).content("{\"fingerprint\":\"" + FINGERPRINT + "\"}"))
                .andExpect(status().isAccepted());
        verify(service).run(same(caller), eq("id"), eq(FINGERPRINT), eq("header-jwt"), isNull());
        verifyNoMoreInteractions(service);
    }

    @Test
    void missingOrMalformedBearerNeverReachesService() throws Exception {
        when(provider.getIfAvailable()).thenReturn(service);
        for (String token : List.of("", "Basic secret", "Bearer ", "Bearer token extra")) {
            mvc.perform(post("/api/agents/plans/id/run").principal(caller).header("Authorization", token)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"fingerprint\":\"" + FINGERPRINT + "\"}"))
                    .andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(service);
    }

    @Test
    void proposeNeedsNoExecutionCredentialsAndGetCancelUseTrustedPrincipal() throws Exception {
        when(provider.getIfAvailable()).thenReturn(service);
        mvc.perform(post("/api/agents/plans").principal(caller).contentType(MediaType.APPLICATION_JSON).content(PLAN))
                .andExpect(status().isCreated());
        mvc.perform(get("/api/agents/plans/id").principal(caller)).andExpect(status().isOk());
        mvc.perform(delete("/api/agents/plans/id").principal(caller)).andExpect(status().isOk());
        verify(service).propose(same(caller), any(PlatformContracts.PlanRequest.class));
        verify(service).get(same(caller), eq("id"));
        verify(service).cancel(same(caller), eq("id"));
        verifyNoMoreInteractions(service);
    }
}
