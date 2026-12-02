package org.taniwha.agents.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.taniwha.agents.JadeDemoRuntime;
import org.taniwha.agents.ReadToolAdapter;
import org.taniwha.tools.*;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.taniwha.agents.platform.PlatformContracts.*;

class SpecialistRuntimeTest {
    private final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    private final AgentToolBridge bridge=mock(AgentToolBridge.class);
    private final SpecialistRolePolicy roles=new SpecialistRolePolicy(mock(ToolCatalog.class));
    private JadeDemoRuntime runtime;
    private final Scope scope=new Scope(ScopeKind.PROJECT,"p1");

    @BeforeEach void start() throws Exception {
        int port;
        try(var socket=new java.net.ServerSocket(0,0,java.net.InetAddress.getByName("127.0.0.1"))) { port=socket.getLocalPort(); }
        var descriptor=mock(ToolCatalog.Descriptor.class);
        when(descriptor.effect()).thenReturn(ToolOperation.Effect.READ_ONLY);
        when(bridge.describe(any())).thenReturn(descriptor);
        runtime=new JadeDemoRuntime(mock(ReadToolAdapter.class),new ToolAccess(null,null),json,port,15,bridge,roles);
        runtime.start();
    }
    @AfterEach void stop() { if(runtime!=null) runtime.stop(); }

    @Test void actualCoordinatorDelegatesToDistinctSpecialistsUsingFipaWithoutTransportingCredentials() throws Exception {
        var discovery=new Step("system.capabilities",1,json.createObjectNode());
        var mapping=new Step("schema.get",1,json.createObjectNode());
        when(bridge.invoke(eq(Role.DISCOVERY),any(),eq(scope),eq(discovery))).thenReturn(json.createObjectNode().put("semanticIntegration",false));
        when(bridge.invoke(eq(Role.MAPPING),any(),eq(scope),eq(mapping))).thenReturn(json.getNodeFactory().textNode("schema"));
        var report=runtime.executePlan(approved(List.of(discovery,mapping))).get(10,TimeUnit.SECONDS);
        assertThat(report.steps()).extracting(SpecialistPlatform.StepResult::role).containsExactly(Role.DISCOVERY,Role.MAPPING);
        assertThat(report.steps()).allMatch(step->step.error()==null);
        assertThat(report.messages()).hasSize(6);
        for(int i=0;i<6;i+=3) {
            assertThat(report.messages().get(i).performative()).isEqualTo("REQUEST");
            assertThat(report.messages().get(i+1).performative()).isEqualTo("AGREE");
            assertThat(report.messages().get(i+2).performative()).isEqualTo("INFORM");
            assertThat(report.messages().get(i+2).inReplyTo()).isEqualTo(report.messages().get(i).replyWith());
        }
        assertThat(json.writeValueAsString(report)).doesNotContain("host-jwt-secret","host-tgt-secret","mediata-task-proof");
        verify(bridge).invoke(eq(Role.DISCOVERY),any(),eq(scope),eq(discovery));
        verify(bridge).invoke(eq(Role.MAPPING),any(),eq(scope),eq(mapping));
    }

    @Test void failureStopsThePlanWithoutExecutingTheNextSpecialistOrRetrying() throws Exception {
        var first=new Step("system.capabilities",1,json.createObjectNode());
        var second=new Step("schema.get",1,json.createObjectNode());
        var third=new Step("provenance.export",1,json.createObjectNode().put("projectId","p1"));
        when(bridge.invoke(eq(Role.DISCOVERY),any(),any(),eq(first))).thenReturn(json.createObjectNode());
        when(bridge.invoke(eq(Role.MAPPING),any(),any(),eq(second))).thenThrow(new ToolException(ToolError.Code.ACCESS_DENIED,
                "Denied",ToolError.Retry.NEVER,ToolError.Outcome.NOT_STARTED));
        var report=runtime.executePlan(approved(List.of(first,second,third))).get(10,TimeUnit.SECONDS);
        assertThat(report.steps()).hasSize(2);
        assertThat(report.steps().get(1).error().code()).isEqualTo(ToolError.Code.ACCESS_DENIED);
        verify(bridge,times(1)).invoke(eq(Role.MAPPING),any(),any(),eq(second));
        verify(bridge,never()).invoke(eq(Role.PROVENANCE),any(),any(),any());
        assertThat(report.messages()).extracting(org.taniwha.agents.AgentContracts.MessageTrace::performative)
                .contains("FAILURE");
    }

    @Test void concurrentUsersShareSpecialistsButKeepHostContextsAndConversationsSeparate() throws Exception {
        var step=new Step("system.capabilities",1,json.createObjectNode());
        var barrier=new java.util.concurrent.CyclicBarrier(2);
        when(bridge.invoke(eq(Role.DISCOVERY),any(),any(),eq(step))).thenAnswer(call->{
            ToolCallContext context=call.getArgument(1);
            barrier.await(5,TimeUnit.SECONDS);
            return json.createObjectNode().put("owner",context.authentication().getName());
        });
        var alice=approved(List.of(step));
        var bobContext=new ToolCallContext(UsernamePasswordAuthenticationToken.authenticated("bob",null,List.of()),"bob-jwt","bob-tgt","bob-call",Set.of());
        var bob=new ApprovedPlan("bob-plan",scope,List.of(step),List.of(bobContext),Instant.now().plusSeconds(20));
        var a=runtime.executePlan(alice); var b=runtime.executePlan(bob);
        var ar=a.get(10,TimeUnit.SECONDS); var br=b.get(10,TimeUnit.SECONDS);
        assertThat(ar.steps().get(0).result().path("owner").asText()).isEqualTo("alice");
        assertThat(br.steps().get(0).result().path("owner").asText()).isEqualTo("bob");
        assertThat(ar.messages().get(0).conversationId()).isNotEqualTo(br.messages().get(0).conversationId());
        assertThat(json.writeValueAsString(ar)+json.writeValueAsString(br)).doesNotContain("host-jwt-secret","host-tgt-secret","bob-jwt","bob-tgt");
    }

    @Test void progressReportsAssignmentAcceptanceAndActualWorkerStartBeforeTheToolReturns() throws Exception {
        var entered=new java.util.concurrent.CountDownLatch(1);
        var release=new java.util.concurrent.CountDownLatch(1);
        var events=new java.util.concurrent.CopyOnWriteArrayList<PlanProgress>();
        var step=new Step("system.capabilities",1,json.createObjectNode());
        when(bridge.invoke(eq(Role.DISCOVERY),any(),any(),eq(step))).thenAnswer(call->{
            entered.countDown(); release.await(5,TimeUnit.SECONDS); return json.createObjectNode();
        });
        var original=approved(List.of(step));
        var plan=new ApprovedPlan(original.id(),original.scope(),original.steps(),original.contexts(),original.deadline(),events::add);
        var future=runtime.executePlan(plan);
        try {
            assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
            var live=events.get(events.size()-1);
            assertThat(live.events()).extracting(ProgressEvent::stage).contains(ProgressStage.ASSIGNED,ProgressStage.ACCEPTED,ProgressStage.STARTED)
                    .doesNotContain(ProgressStage.COMPLETED);
            assertThat(future.isDone()).isFalse();
        } finally { release.countDown(); }
        future.get(10,TimeUnit.SECONDS);
        var finished=events.get(events.size()-1);
        assertThat(finished.completedSteps()).isEqualTo(1);
        assertThat(finished.events().get(finished.events().size()-1).actor()).isEqualTo(ProgressActor.COORDINATOR);
        assertThat(finished.events().get(finished.events().size()-1).stage()).isEqualTo(ProgressStage.COMPLETED);
        assertThat(json.writeValueAsString(finished)).doesNotContain("host-jwt-secret","host-tgt-secret","mediata-task-proof");
    }

    private ApprovedPlan approved(List<Step> steps) {
        var caller=UsernamePasswordAuthenticationToken.authenticated("alice",null,List.of());
        var contexts=java.util.stream.IntStream.range(0,steps.size()).mapToObj(index->
                new ToolCallContext(caller,"host-jwt-secret","host-tgt-secret","plan-"+index,Set.of())).toList();
        return new ApprovedPlan("plan",scope,steps,contexts,Instant.now().plusSeconds(20));
    }
}
