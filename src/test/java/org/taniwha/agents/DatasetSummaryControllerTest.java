package org.taniwha.agents;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.http.MediaType;
import org.taniwha.exception.GlobalExceptionHandler;
import org.taniwha.tools.ToolAccess;
import org.taniwha.tools.ToolCallContext;
import java.util.List;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.assertj.core.api.Assertions.*;

class DatasetSummaryControllerTest {
    @SuppressWarnings("unchecked") private final ObjectProvider<DatasetSummaryService> provider=mock(ObjectProvider.class);
    private final DatasetSummaryService service=mock(DatasetSummaryService.class);
    private final org.springframework.security.core.Authentication caller=UsernamePasswordAuthenticationToken.authenticated("alice",null,List.of());
    private final org.springframework.test.web.servlet.MockMvc mvc=MockMvcBuilders.standaloneSetup(
            new DatasetSummaryController(provider,new ToolAccess(null,null))).setControllerAdvice(new GlobalExceptionHandler()).build();

    @Test void summaryIsUnavailableWhenMasterSwitchIsOff() throws Exception {
        mvc.perform(get("/api/agents/summaries/run1").principal(caller)).andExpect(status().isServiceUnavailable());
        verifyNoInteractions(service);
    }
    @Test void privateDatasetListingRequiresBothSessionHeaders() throws Exception {
        mvc.perform(get("/api/agents/summary/datasets").principal(caller).param("projectId","p1")
                .header("Authorization","Bearer header-jwt")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
    @Test void trustedHeadersCannotBeReplacedByIdentityOrCredentialsInTheBody() throws Exception {
        when(provider.getIfAvailable()).thenReturn(service);
        mvc.perform(post("/api/agents/summaries").principal(caller)
                .header("Authorization","Bearer header-jwt").header("Kerberos-TGT","header-tgt")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"projectId":"p1","nodeId":"n1","fileName":"sample.csv","variables":[],"filters":[],
                        "userToken":"body-token","kerberosTgt":"body-tgt","authentication":{"name":"mallory"}}
                        """)).andExpect(status().isAccepted());
        var context=org.mockito.ArgumentCaptor.forClass(ToolCallContext.class);
        verify(service).start(context.capture(),any());
        assertThat(context.getValue().authentication()).isSameAs(caller);
        assertThat(org.springframework.test.util.ReflectionTestUtils.getField(context.getValue(),"userToken")).isEqualTo("header-jwt");
        assertThat(org.springframework.test.util.ReflectionTestUtils.getField(context.getValue(),"kerberosTgt")).isEqualTo("header-tgt");
    }
}
