package org.taniwha.agents.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.taniwha.agents.JadeDemoRuntime;
import org.taniwha.tools.*;
import org.taniwha.tools.dto.DiscoveryToolContracts.ProjectSummary;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;
import static org.taniwha.agents.platform.PlatformContracts.*;

class PlanAsyncStateTest {
    @Test void acceptedNodeJobIsSubmittedNotCompletedAndCannotBeResubmittedByReplay() {
        var runtime=mock(JadeDemoRuntime.class); var bridge=mock(AgentToolBridge.class);
        var discovery=mock(DiscoveryTools.class); var json=new ObjectMapper().findAndRegisterModules();
        var caller=UsernamePasswordAuthenticationToken.authenticated("alice",null,List.of());
        when(discovery.projects(caller)).thenReturn(List.of(new ProjectSummary("p1","Project","")));
        when(bridge.normalize(any())).thenAnswer(call->call.getArgument(0));
        var descriptor=mock(ToolCatalog.Descriptor.class);
        when(descriptor.effect()).thenReturn(ToolOperation.Effect.START_PROCESSING);
        when(descriptor.enabled()).thenReturn(true); when(descriptor.execution()).thenReturn(ToolOperation.Execution.OPTIONAL_JOB);
        when(bridge.describe(any())).thenReturn(descriptor); when(bridge.approvalInput(any())).thenReturn(Map.of());
        var future=new CompletableFuture<SpecialistPlatform.PlanReport>(); when(runtime.executePlan(any())).thenReturn(future);
        try(var service=new ClosingService(runtime,bridge,discovery,json)) {
            var step=new Step("harmonization.start",1,json.createObjectNode());
            var proposal=service.value.propose(caller,new PlanRequest(new Scope(ScopeKind.PROJECT,"p1"),List.of(step)));
            service.value.run(caller,proposal.id(),proposal.fingerprint(),"host-jwt",null);
            future.complete(new SpecialistPlatform.PlanReport(List.of(new SpecialistPlatform.StepResult(0,step.tool(),Role.HARMONIZATION,
                    json.createObjectNode().put("accepted",true).put("jobId","job1"),null)),List.of()));
            assertThat(service.value.get(caller,proposal.id()).state()).isEqualTo(AgentPlanService.State.SUBMITTED);
            assertThat(service.value.run(caller,proposal.id(),proposal.fingerprint(),"host-jwt",null).state()).isEqualTo(AgentPlanService.State.SUBMITTED);
            verify(runtime,times(1)).executePlan(any());
        }
    }
    private static final class ClosingService implements AutoCloseable {
        final AgentPlanService value;
        ClosingService(JadeDemoRuntime runtime,AgentToolBridge bridge,DiscoveryTools discovery,ObjectMapper json) {
            value=new AgentPlanService(runtime,bridge,new ToolAccess(null,null),discovery,json);
        }
        public void close() { value.close(); }
    }
}
