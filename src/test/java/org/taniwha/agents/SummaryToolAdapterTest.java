package org.taniwha.agents;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.taniwha.tools.*;
import org.taniwha.tools.dto.NodeToolContracts.*;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class SummaryToolAdapterTest {
    private final NodeDatasetTools tools=mock(NodeDatasetTools.class);
    private final SummaryToolAdapter adapter=new SummaryToolAdapter(tools);
    private final ToolCallContext context=ToolCallContext.readOnly(UsernamePasswordAuthenticationToken.authenticated("alice",null,List.of()));
    private final Node node=new Node("node1","project1");
    private final Datasets request=new Datasets(node,List.of("sample.csv"));

    @Test void reusesImmediateAggregateWithoutPolling() throws Exception {
        var result=new ObjectMapper().readTree("[{\"fileName\":\"sample.csv\"}]");
        when(tools.profile(context,request)).thenReturn(new ProcessingResult(false,null,result));
        assertThat(adapter.execute(context,new AgentContracts.SummaryProfile(request))).isSameAs(result);
        verify(tools).profile(context,request); verifyNoMoreInteractions(tools);
    }
    @Test void pollsOnlyTheOwnedDiscoveryJobAndDoesNotResubmit() throws Exception {
        var job=new JobQuery(node,JobKind.DISCOVERY,"job1");
        var result=new ObjectMapper().readTree("[]");
        when(tools.profile(context,request)).thenReturn(new ProcessingResult(true,"job1",null));
        when(tools.result(context,job)).thenReturn(new JobResult("job1","RUNNING",null),new JobResult("job1","DONE",result));
        assertThat(adapter.execute(context,new AgentContracts.SummaryProfile(request))).isSameAs(result);
        verify(tools,times(1)).profile(context,request); verify(tools,times(2)).result(context,job);
        verify(tools,never()).cancel(any(),any());
    }
    @Test void interruptionCancelsOnlyItsOwnJobWithAnExactHostGrant() {
        var job=new JobQuery(node,JobKind.DISCOVERY,"job1");
        when(tools.profile(context,request)).thenReturn(new ProcessingResult(true,"job1",null));
        when(tools.cancel(any(),eq(job))).thenAnswer(call->{
            call.<ToolCallContext>getArgument(0).requireApproval("node_jobs.cancel",job);
            return new JobStatus("job1","CANCELLED",0,null,null);
        });
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(()->adapter.execute(context,new AgentContracts.SummaryProfile(request))).isInstanceOf(InterruptedException.class);
            verify(tools).cancel(any(),eq(job));
            verify(tools,never()).result(any(),any());
        } finally { Thread.interrupted(); }
    }
    @Test void failedJobDoesNotRetryOrReturnAnUnfilteredFallback() {
        var job=new JobQuery(node,JobKind.DISCOVERY,"job1");
        when(tools.profile(context,request)).thenReturn(new ProcessingResult(true,"job1",null));
        when(tools.result(context,job)).thenReturn(new JobResult("job1","FAILED",null));
        assertThatThrownBy(()->adapter.execute(context,new AgentContracts.SummaryProfile(request))).isInstanceOf(ToolException.class);
        verify(tools,times(1)).profile(context,request); verify(tools,times(1)).result(context,job);
    }
}
