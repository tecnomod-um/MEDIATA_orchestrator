package org.taniwha.agents.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import jade.core.AID;
import jade.core.Agent;
import jade.domain.DFService;
import jade.domain.FIPAAgentManagement.DFAgentDescription;
import jade.domain.FIPAAgentManagement.ServiceDescription;
import jade.domain.FIPANames;
import jade.lang.acl.ACLMessage;
import jade.wrapper.AgentContainer;
import org.junit.jupiter.api.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.taniwha.agents.JadeDemoRuntime;
import org.taniwha.agents.ReadToolAdapter;
import org.taniwha.agents.platform.PlatformContracts.*;
import org.taniwha.service.ProjectService;
import org.taniwha.service.UserService;
import org.taniwha.tools.*;

import java.lang.reflect.Field;
import java.net.ServerSocket;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SpecialistPlatformTest {
    private final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    private JadeDemoRuntime runtime;
    private AgentContainer container;
    private SpecialistPlatform platform;
    private ThreadPoolExecutor workers;
    private AgentToolBridge bridge;
    private SpecialistRolePolicy roles;

    @BeforeAll void boot() throws Exception {
        int port;
        try(var socket=new ServerSocket(0)) { port=socket.getLocalPort(); }
        runtime=new JadeDemoRuntime(mock(ReadToolAdapter.class),
                new ToolAccess(mock(UserService.class),mock(ProjectService.class)),json,port,30);
        runtime.start(); container=(AgentContainer)field(runtime,"container");
    }
    @AfterAll void shutdown() { if(runtime!=null) runtime.close(); }
    @BeforeEach void start() {
        bridge=mock(AgentToolBridge.class); roles=mock(SpecialistRolePolicy.class);
        when(roles.roleFor("projects.list")).thenReturn(Role.DISCOVERY);
        when(roles.roleFor("schema.get")).thenReturn(Role.MAPPING);
        var descriptor=mock(ToolCatalog.Descriptor.class);
        when(descriptor.effect()).thenReturn(ToolOperation.Effect.READ_ONLY);
        when(bridge.describe(any())).thenReturn(descriptor);
        workers=new ThreadPoolExecutor(2,2,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(8));
        platform=new SpecialistPlatform(container,bridge,roles,json,workers); platform.start();
    }
    @AfterEach void stop() throws Exception {
        platform.close(); workers.shutdownNow(); assertThat(workers.awaitTermination(5,TimeUnit.SECONDS)).isTrue();
    }

    @Test void allRolesAreRegisteredBeforeStartReturnsAndDeregisterOnClose() throws Exception {
        assertThat(registeredRoles()).containsExactlyInAnyOrder(Role.values());
        platform.close();
        assertThat(registeredRoles()).isEmpty();
        assertThat(workers.isShutdown()).isFalse();
    }

    @Test void submittedExternalJobStopsDelegationBeforeFollowingSteps() throws Exception {
        when(roles.roleFor("harmonization.start")).thenReturn(Role.HARMONIZATION);
        var jobDescriptor=mock(ToolCatalog.Descriptor.class);
        when(jobDescriptor.execution()).thenReturn(ToolOperation.Execution.OPTIONAL_JOB);
        when(jobDescriptor.effect()).thenReturn(ToolOperation.Effect.START_PROCESSING);
        when(bridge.describe(argThat(step->step!=null && step.tool().equals("harmonization.start")))).thenReturn(jobDescriptor);
        var plan=plan(Instant.now().plusSeconds(10),"harmonization.start","schema.get");
        when(bridge.invoke(eq(Role.HARMONIZATION),any(),any(),any()))
                .thenReturn(json.createObjectNode().put("accepted",true).put("jobId","owned-job"));
        var report=platform.execute(plan).get(5,TimeUnit.SECONDS);
        assertThat(report.steps()).hasSize(1);
        assertThat(report.steps().get(0).result().path("jobId").asText()).isEqualTo("owned-job");
        verify(bridge,never()).invoke(eq(Role.MAPPING),any(),any(),any());
    }

    @Test void delegatesInOrderUsingEachHostContextAndReportsRealFipaHeaders() throws Exception {
        var plan=plan(Instant.now().plusSeconds(10),"projects.list","schema.get");
        var calls=new CopyOnWriteArrayList<String>();
        when(bridge.invoke(any(),any(),any(),any())).thenAnswer(call->{
            assertThat(Thread.currentThread().getName()).doesNotContain("specialist-");
            Step step=call.getArgument(3); calls.add(step.tool());
            return json.createObjectNode().put("status","accepted_pending");
        });
        var report=platform.execute(plan).get(5,TimeUnit.SECONDS);
        assertThat(calls).containsExactly("projects.list","schema.get");
        assertThat(report.steps()).extracting(SpecialistPlatform.StepResult::role).containsExactly(Role.DISCOVERY,Role.MAPPING);
        assertThat(report.steps()).allSatisfy(step->{
            assertThat(step.error()).isNull(); assertThat(step.result().path("status").asText()).isEqualTo("accepted_pending");
        });
        verify(bridge).invoke(Role.DISCOVERY,plan.contexts().get(0),plan.scope(),plan.steps().get(0));
        verify(bridge).invoke(Role.MAPPING,plan.contexts().get(1),plan.scope(),plan.steps().get(1));
        assertThat(report.messages()).extracting(m->m.performative())
                .containsExactly("REQUEST","AGREE","INFORM","REQUEST","AGREE","INFORM");
        for(int i=0;i<6;i+=3) {
            var request=report.messages().get(i);
            for(var response:report.messages().subList(i+1,i+3)) {
                assertThat(response.sender()).isEqualTo(request.receiver());
                assertThat(response.receiver()).isEqualTo(request.sender());
                assertThat(response.conversationId()).isEqualTo(request.conversationId());
                assertThat(response.inReplyTo()).isEqualTo(request.replyWith());
            }
        }
        assertThat(json.writeValueAsString(report.messages())).doesNotContain("secret-input","secret-jwt","secret-tgt");
        assertThat(((Map<?,?>)field(platform,"sessions"))).isEmpty();
    }

    @Test void failureIsANormalReportPreservesEarlierStepsAndDoesNotRunLaterSteps() throws Exception {
        when(bridge.invoke(any(),any(),any(),any())).thenReturn(json.createObjectNode().put("ok",true))
                .thenThrow(new ToolException(ToolError.Code.ACCESS_DENIED,"secret-jwt",ToolError.Retry.NEVER,ToolError.Outcome.NOT_STARTED));
        var report=platform.execute(plan(Instant.now().plusSeconds(10),"projects.list","schema.get","projects.list"))
                .get(5,TimeUnit.SECONDS);
        assertThat(report.steps()).hasSize(2);
        assertThat(report.steps().get(0).error()).isNull();
        assertThat(report.steps().get(1).error().code()).isEqualTo(ToolError.Code.ACCESS_DENIED);
        assertThat(report.steps().get(1).error().message()).doesNotContain("secret");
        assertThat(report.messages()).extracting(m->m.performative()).containsExactly("REQUEST","AGREE","INFORM","REQUEST","AGREE","FAILURE");
        verify(bridge,times(2)).invoke(any(),any(),any(),any());
    }

    @Test void expiredPlanNeverInvokesBridge() throws Exception {
        var report=platform.execute(plan(Instant.now().minusMillis(1),"projects.list")).get(5,TimeUnit.SECONDS);
        assertThat(report.steps().get(0).error().code()).isEqualTo(ToolError.Code.TIMEOUT);
        assertThat(report.steps().get(0).error().outcome()).isEqualTo(ToolError.Outcome.NOT_STARTED);
        assertThat(report.messages()).isEmpty(); verifyNoInteractions(bridge);
    }

    @Test void unexpectedReadFailureDoesNotClaimMutationOutcomeUnknown() throws Exception {
        when(bridge.invoke(any(),any(),any(),any())).thenThrow(new IllegalStateException("secret-jwt"));
        var report=platform.execute(plan(Instant.now().plusSeconds(5),"projects.list")).get(3,TimeUnit.SECONDS);
        assertThat(report.steps().get(0).error().code()).isEqualTo(ToolError.Code.INTERNAL_ERROR);
        assertThat(report.steps().get(0).error().outcome()).isEqualTo(ToolError.Outcome.NOT_STARTED);
        assertThat(report.steps().get(0).error().message()).doesNotContain("secret");
    }

    @Test void unexpectedMutationFailureRequiresReconciliationAndIsNotRetried() throws Exception {
        var descriptor=mock(ToolCatalog.Descriptor.class);
        when(descriptor.effect()).thenReturn(ToolOperation.Effect.START_PROCESSING);
        when(bridge.describe(any())).thenReturn(descriptor);
        when(bridge.invoke(any(),any(),any(),any())).thenThrow(new IllegalStateException("secret-jwt"));
        var report=platform.execute(plan(Instant.now().plusSeconds(5),"projects.list","schema.get")).get(3,TimeUnit.SECONDS);
        assertThat(report.steps()).hasSize(1);
        assertThat(report.steps().get(0).error().code()).isEqualTo(ToolError.Code.OUTCOME_UNKNOWN);
        assertThat(report.steps().get(0).error().retry()).isEqualTo(ToolError.Retry.RECONCILE_FIRST);
        verify(bridge,times(1)).invoke(any(),any(),any(),any());
    }

    @Test void deadlineInterruptsCurrentWorkAndDoesNotRunNextStep() throws Exception {
        var entered=new CountDownLatch(1); var interrupted=new CountDownLatch(1);
        when(bridge.invoke(any(),any(),any(),any())).thenAnswer(call->{
            entered.countDown(); try { new CountDownLatch(1).await(); }
            catch(InterruptedException stopped) { interrupted.countDown(); throw stopped; }
            return json.nullNode();
        });
        var future=platform.execute(plan(Instant.now().plusSeconds(2),"projects.list","schema.get"));
        assertThat(entered.await(1,TimeUnit.SECONDS)).isTrue();
        var report=future.get(4,TimeUnit.SECONDS);
        assertThat(report.steps()).hasSize(1);
        assertThat(report.steps().get(0).error().code()).isEqualTo(ToolError.Code.TIMEOUT);
        assertThat(report.steps().get(0).error().outcome()).isEqualTo(ToolError.Outcome.UNKNOWN);
        assertThat(interrupted.await(1,TimeUnit.SECONDS)).isTrue();
        verify(bridge,times(1)).invoke(any(),any(),any(),any());
    }

    @Test void cancelledPlanInterruptsWorkerAndReleasesCapacity() throws Exception {
        var entered=new CountDownLatch(1); var interrupted=new CountDownLatch(1);
        when(bridge.invoke(any(),any(),any(),any())).thenAnswer(call->{
            entered.countDown(); try { new CountDownLatch(1).await(); }
            catch(InterruptedException stopped) { interrupted.countDown(); throw stopped; }
            return json.nullNode();
        });
        var future=platform.execute(plan(Instant.now().plusSeconds(10),"projects.list","schema.get"));
        assertThat(entered.await(2,TimeUnit.SECONDS)).isTrue(); future.cancel(true);
        assertThat(interrupted.await(2,TimeUnit.SECONDS)).isTrue();
        assertThat(((Map<?,?>)field(platform,"sessions"))).isEmpty();
        verify(bridge,times(1)).invoke(any(),any(),any(),any());
    }

    @Test void helperCapacityIsEightEvenWithAnExternallyOwnedWorkerPool() throws Exception {
        var release=new CountDownLatch(1);
        when(bridge.invoke(any(),any(),any(),any())).thenAnswer(call->{ release.await(); return json.nullNode(); });
        var pending=new ArrayList<CompletableFuture<SpecialistPlatform.PlanReport>>();
        try {
            for(int i=0;i<8;i++) pending.add(platform.execute(plan(Instant.now().plusSeconds(10),"projects.list")));
            assertThatThrownBy(()->platform.execute(plan(Instant.now().plusSeconds(10),"projects.list")).get())
                    .hasCauseInstanceOf(ToolException.class);
            platform.close(); assertThat(pending).allMatch(CompletableFuture::isCancelled);
        } finally { release.countDown(); }
    }

    @Test void parentExceptionalCompletionInterruptsWorkAndRemovesSession() throws Exception {
        var entered=new CountDownLatch(1); var interrupted=new CountDownLatch(1);
        when(bridge.invoke(any(),any(),any(),any())).thenAnswer(call->{
            entered.countDown(); try { new CountDownLatch(1).await(); }
            catch(InterruptedException stopped) { interrupted.countDown(); throw stopped; }
            return json.nullNode();
        });
        var future=platform.execute(plan(Instant.now().plusSeconds(10),"projects.list","schema.get"));
        assertThat(entered.await(2,TimeUnit.SECONDS)).isTrue();
        future.completeExceptionally(new TimeoutException("Parent timeout"));
        assertThat(interrupted.await(2,TimeUnit.SECONDS)).isTrue();
        assertThat(((Map<?,?>)field(platform,"sessions"))).isEmpty();
        verify(bridge,times(1)).invoke(any(),any(),any(),any());
    }

    @Test void workerRejectionIsAFailureReportNotARetry() throws Exception {
        workers.shutdownNow();
        var report=platform.execute(plan(Instant.now().plusSeconds(10),"projects.list","schema.get")).get(5,TimeUnit.SECONDS);
        assertThat(report.steps()).hasSize(1);
        assertThat(report.steps().get(0).error().code()).isEqualTo(ToolError.Code.CAPACITY_EXCEEDED);
        assertThat(report.messages()).extracting(m->m.performative()).containsExactly("REQUEST","AGREE","FAILURE");
        verifyNoInteractions(bridge);
    }

    @Test void resultsHaveACumulativeTwoMegabyteHostOnlyLimit() throws Exception {
        when(bridge.invoke(any(),any(),any(),any())).thenReturn(json.getNodeFactory().textNode("x".repeat(1_100_000)));
        var report=platform.execute(plan(Instant.now().plusSeconds(10),"projects.list","schema.get","projects.list")).get(5,TimeUnit.SECONDS);
        assertThat(report.steps()).hasSize(2);
        assertThat(report.steps().get(0).result().asText()).hasSize(1_100_000);
        assertThat(report.steps().get(1).result()).isNull();
        assertThat(report.steps().get(1).error().code()).isEqualTo(ToolError.Code.RESULT_UNAVAILABLE);
        assertThat(report.steps().get(1).error().outcome()).isEqualTo(ToolError.Outcome.COMPLETED);
        verify(bridge,times(2)).invoke(any(),any(),any(),any());
    }

    @Test void forgedAndReplayedAclCannotDuplicateOrAdvanceAnAdmittedStep() throws Exception {
        var entered=new CountDownLatch(1); var release=new CountDownLatch(1);
        when(bridge.invoke(any(),any(),any(),any())).thenAnswer(call->{
            entered.countDown(); release.await(); return json.nullNode();
        });
        var future=platform.execute(plan(Instant.now().plusSeconds(10),"projects.list","schema.get"));
        try {
            assertThat(entered.await(2,TimeUnit.SECONDS)).isTrue();
            Object session=((Map<?,?>)field(platform,"sessions")).values().iterator().next();
            var sent=new CompletableFuture<Void>();
            probe(agent->{
                try {
                    for(int i=0;i<6;i++) {
                        var request=new ACLMessage(i==5?ACLMessage.INFORM:ACLMessage.REQUEST);
                        AID target=(AID)field(session,i==5?"owner":"target");
                        request.addReceiver(target);
                        request.setSender(i==0?agent.getAID():(AID)field(session,i==5?"target":"owner"));
                        request.setConversationId((String)field(session,"id"));
                        request.setProtocol(FIPANames.InteractionProtocol.FIPA_REQUEST);
                        request.setOntology("mediata-specialists-v1"); request.setLanguage("text/plain");
                        request.setContent(field(session,"id")+":"+(i==3?1:0));
                        request.setReplyWith(i==2?"wrong":(String)field(session,"correlation"));
                        request.setInReplyTo((String)field(session,"correlation"));
                        request.addUserDefinedParameter("mediata-task-proof",i==1?"wrong":(String)field(session,"proof"));
                        agent.send(request);
                    }
                    sent.complete(null);
                } catch(Exception failure) { sent.completeExceptionally(failure); }
            });
            sent.get(2,TimeUnit.SECONDS);
            assertThat(future.isDone()).isFalse();
            verify(bridge,times(1)).invoke(any(),any(),any(),any());
        } finally { release.countDown(); }
        var report=future.get(5,TimeUnit.SECONDS);
        assertThat(report.steps()).hasSize(2);
        assertThat(report.messages()).hasSize(6);
        verify(bridge,times(2)).invoke(any(),any(),any(),any());
    }

    @Test void startupFailureAndUnavailableExecuteAreSanitized() throws Exception {
        var broken=mock(AgentContainer.class);
        when(broken.acceptNewAgent(anyString(),any(Agent.class))).thenThrow(new IllegalStateException("secret-jwt"));
        try(var helper=new SpecialistPlatform(broken,bridge,roles,json,workers)) {
            assertThatThrownBy(helper::start).isInstanceOf(ToolException.class).hasNoCause().hasMessageNotContaining("secret");
            assertThatThrownBy(()->helper.execute(plan(Instant.now().plusSeconds(5),"projects.list")).get())
                    .hasCauseInstanceOf(ToolException.class);
        }
    }

    private ApprovedPlan plan(Instant deadline,String... tools) {
        var steps=Arrays.stream(tools).map(tool->new Step(tool,1,json.createObjectNode().put("value","secret-input"))).toList();
        var contexts=Arrays.stream(tools).map(tool->new ToolCallContext(
                UsernamePasswordAuthenticationToken.authenticated("alice",null,List.of()),"secret-jwt","secret-tgt",Set.of())).toList();
        return new ApprovedPlan(UUID.randomUUID().toString(),new Scope(ScopeKind.PROJECT,"p1"),steps,contexts,deadline);
    }
    private Set<Role> registeredRoles() throws Exception {
        var found=new CompletableFuture<Set<Role>>();
        probe(agent->{
            try {
                var registered=EnumSet.noneOf(Role.class);
                for(Role role:Role.values()) {
                    var query=new DFAgentDescription(); var service=new ServiceDescription();
                    service.setType("mediata-specialists-v1-"+role.name()); query.addServices(service);
                    if(DFService.search(agent,query).length>0) registered.add(role);
                }
                found.complete(registered);
            } catch(Exception failure) { found.completeExceptionally(failure); }
        });
        return found.get(3,TimeUnit.SECONDS);
    }
    private void probe(Consumer<Agent> action) throws Exception {
        container.acceptNewAgent("probe-"+UUID.randomUUID(),new Agent() {
            @Override protected void setup() { try { action.accept(this); } finally { doDelete(); } }
        }).start();
    }
    private static Object field(Object owner,String name) throws Exception {
        Field field=owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
}
