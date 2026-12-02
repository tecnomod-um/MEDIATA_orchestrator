package org.taniwha.agents.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;
import org.taniwha.agents.JadeDemoRuntime;
import org.taniwha.tools.*;
import org.taniwha.tools.dto.DiscoveryToolContracts.ProjectSummary;

import java.time.*;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.taniwha.agents.platform.PlatformContracts.*;
import static org.taniwha.agents.platform.AgentPlanService.State;

class AgentPlanServiceTest {
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final JadeDemoRuntime runtime = mock(JadeDemoRuntime.class);
    private final AgentToolBridge bridge = mock(AgentToolBridge.class);
    private final DiscoveryTools discovery = mock(DiscoveryTools.class);
    private final Authentication alice = caller("alice");
    private final Authentication bob = caller("bob");
    private final MutableClock clock = new MutableClock();
    private final AgentPlanService service = new AgentPlanService(runtime, bridge,
            new ToolAccess(null, null), discovery, json, clock);
    private final CompletableFuture<SpecialistPlatform.PlanReport> future = new CompletableFuture<>();
    private Scope scope;

    @BeforeEach
    void setup() throws Exception {
        scope = json.readValue("{\"kind\":\"PROJECT\",\"projectId\":\"p\"}", Scope.class);
        when(discovery.projects(alice)).thenReturn(List.of(new ProjectSummary("p", "Project", "")));
        when(bridge.normalize(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(bridge.describe(any())).thenAnswer(invocation -> {
            Step step = invocation.getArgument(0);
            var effect = step.tool().equals("test.read") ? ToolOperation.Effect.READ_ONLY
                    : step.tool().equals("test.compute") ? ToolOperation.Effect.COMPUTE
                    : step.tool().equals("test.start") ? ToolOperation.Effect.START_PROCESSING : ToolOperation.Effect.WRITE;
            return new ToolCatalog.Descriptor(step.tool(), "Test", effect, ToolOperation.Permission.AUTHENTICATED,
                    Map.class, Map.class, 1, ToolOperation.Execution.SYNCHRONOUS, false,
                    ToolError.Retry.NEVER, 0, json.createObjectNode(), json.createObjectNode(),
                    ToolOperation.Capability.CORE, true);
        });
        when(bridge.approvalInput(any())).thenReturn(Map.of("typed", "canonical"));
        when(runtime.executePlan(any())).thenReturn(future);
    }

    @AfterEach
    void close() { service.close(); }

    @Test
    void proposalsAreCanonicalSnapshotsAndNeverExecuteEvenReads() {
        Step submitted = step("test.read");
        Step normalized = new Step("test.read", 1, json.createObjectNode().put("canonical", true));
        when(bridge.normalize(submitted)).thenReturn(normalized);
        var proposed = service.propose(alice, new PlanRequest(scope, List.of(submitted)));
        assertThat(proposed.state()).isEqualTo(State.AWAITING_CONFIRMATION);
        assertThat(proposed.requiresApproval()).isTrue();
        assertThat(proposed.expiresAt()).isEqualTo(clock.instant().plus(Duration.ofMinutes(5)));
        assertThat(proposed.fingerprint()).matches("[a-f0-9]{64}");
        assertThat(proposed.steps().get(0).input().path("canonical").asBoolean()).isTrue();
        ((com.fasterxml.jackson.databind.node.ObjectNode) normalized.input()).put("changed", true);
        ((com.fasterxml.jackson.databind.node.ObjectNode) proposed.steps().get(0).input()).put("changed", true);
        assertThat(service.get(alice, proposed.id()).steps().get(0).input().has("changed")).isFalse();
        verifyNoInteractions(runtime);
        verify(bridge, never()).approvalInput(any());
        var contexts = ArgumentCaptor.forClass(ToolCallContext.class);
        verify(bridge, atLeastOnce()).preflight(contexts.capture(), eq(scope), any());
        contexts.getAllValues().forEach(context -> assertThatThrownBy(() ->
                context.requireApproval("test.read", Map.of("typed", "canonical"))).isInstanceOf(AccessDeniedException.class));
    }

    @Test
    void hidesPlansFromOtherOwnersOnEveryOperation() {
        var plan = propose("test.write");
        notFound(() -> service.get(bob, plan.id()));
        notFound(() -> service.cancel(bob, plan.id()));
        notFound(() -> service.run(bob, plan.id(), plan.fingerprint(), "jwt", null));
        verify(discovery, never()).projects(bob);
        verifyNoInteractions(runtime);
    }

    @Test
    void rejectsTamperingAndExpiredDraftsWithoutLaunching() {
        var plan = propose("test.write");
        assertThatThrownBy(() -> run(plan, "0".repeat(64))).isInstanceOfSatisfying(ResponseStatusException.class,
                error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        clock.advance(Duration.ofMinutes(5));
        notFound(() -> run(plan));
        verifyNoInteractions(runtime);
    }

    @Test
    void rechecksProjectAndToolAccessBeforeRunAndReadingResults() {
        var plan = propose("test.read");
        when(discovery.projects(alice)).thenReturn(List.of());
        assertThatThrownBy(() -> run(plan)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.get(alice, plan.id())).isInstanceOf(AccessDeniedException.class);
        when(discovery.projects(alice)).thenReturn(List.of(new ProjectSummary("p", "Project", "")));
        doThrow(new AccessDeniedException("revoked")).when(bridge).preflight(any(), any(), any());
        assertThatThrownBy(() -> run(plan)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(runtime);
    }

    @Test
    void projectMembershipIsRequiredEvenForAuthenticatedOnlyToolsAndGlobalRequiresAdmin() throws Exception {
        when(discovery.projects(alice)).thenReturn(List.of());
        assertThatThrownBy(() -> propose("test.read")).isInstanceOf(AccessDeniedException.class);
        Scope global = json.readValue("{\"kind\":\"GLOBAL\"}", Scope.class);
        assertThatThrownBy(() -> service.propose(alice, new PlanRequest(global, List.of(step("test.read")))))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(runtime);
    }

    @Test
    void onlyRunGrantsExactTypedPerStepApprovalsAndUniqueInvocationIds() {
        var plan = service.propose(alice, new PlanRequest(scope,
                List.of(step("test.write"), step("test.write"), step("test.read"), step("test.compute"), step("test.start"))));
        verify(bridge, never()).approvalInput(any());
        assertThat(run(plan).state()).isEqualTo(State.RUNNING);
        var captured = ArgumentCaptor.forClass(ApprovedPlan.class);
        verify(runtime).executePlan(captured.capture());
        ApprovedPlan approved = captured.getValue();
        assertThat(approved.id()).isEqualTo(plan.id());
        assertThat(approved.deadline()).isEqualTo(clock.instant().plusSeconds(30));
        assertThat(approved.contexts()).hasSize(5);
        assertThat(approved.contexts()).extracting(ToolCallContext::invocationId).doesNotHaveDuplicates();
        for (int i = 0; i < approved.steps().size(); i++) {
            Step step = approved.steps().get(i);
            ToolCallContext context = approved.contexts().get(i);
            assertThat(context.authentication()).isSameAs(alice);
            assertThat(context.invocationId()).isEqualTo(plan.id() + "-" + i);
            if (i == 2 || i == 3) assertThatThrownBy(() -> context.requireApproval(step.tool(), 1,
                    Map.of("typed", "canonical"))).isInstanceOf(AccessDeniedException.class);
            else {
                context.requireApproval(step.tool(), 1, Map.of("typed", "canonical"));
                assertThatThrownBy(() -> context.requireApproval(step.tool(), 1, step.input()))
                        .isInstanceOf(AccessDeniedException.class);
            }
        }
    }

    @Test
    void replayNeverRerunsRunningCompletedOrUnknownFailedWrites() {
        var plan = propose("test.write");
        run(plan);
        assertThat(run(plan).state()).isEqualTo(State.RUNNING);
        future.completeExceptionally(new IllegalStateException("jwt=secret patient-data"));
        var failed = run(plan);
        assertThat(failed.state()).isEqualTo(State.FAILED);
        assertThat(failed.error().outcome()).isEqualTo(ToolError.Outcome.UNKNOWN);
        assertThat(failed.toString()).doesNotContain("secret", "patient-data");
        verify(runtime, times(1)).executePlan(any());
    }

    @Test
    void completedWritesAndCancellationAreStableAndRetainedForFifteenMinutes() {
        var plan = propose("test.write");
        run(plan);
        future.complete(new SpecialistPlatform.PlanReport(List.of(new SpecialistPlatform.StepResult(0,
                "test.write", Role.values()[0], json.createObjectNode().put("accepted", true), null)), List.of()));
        assertThat(run(plan).state()).isEqualTo(State.COMPLETED);
        assertThat(service.cancel(alice, plan.id()).state()).isEqualTo(State.COMPLETED);
        clock.advance(Duration.ofMinutes(15));
        assertThat(run(plan).state()).isEqualTo(State.COMPLETED);
        clock.advance(Duration.ofNanos(1));
        notFound(() -> run(plan));
        verify(runtime, times(1)).executePlan(any());
    }

    @Test
    void cancellationStopsFutureAndCannotBeOverwritten() {
        var plan = propose("test.write");
        run(plan);
        assertThat(service.cancel(alice, plan.id()).state()).isEqualTo(State.CANCELLED);
        assertThat(future).isCancelled();
        assertThat(run(plan).state()).isEqualTo(State.CANCELLED);
        verify(runtime, times(1)).executePlan(any());
    }

    @Test
    void synchronousLaunchFailureIsTerminalNotRetryable() {
        var plan = propose("test.write");
        when(runtime.executePlan(any())).thenThrow(new IllegalStateException("secret"));
        assertThat(run(plan).state()).isEqualTo(State.FAILED);
        assertThat(run(plan).state()).isEqualTo(State.FAILED);
        verify(runtime, times(1)).executePlan(any());
    }

    @Test
    void onlyOneActivePlanPerCallerIncludingDrafts() {
        var plan = propose("test.read");
        assertThatThrownBy(() -> propose("test.read")).isInstanceOfSatisfying(ResponseStatusException.class,
                error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        service.cancel(alice, plan.id());
        assertThat(propose("test.read").state()).isEqualTo(State.AWAITING_CONFIRMATION);
    }

    @Test
    void concurrentRunsLaunchExactlyOnce() throws Exception {
        var plan = propose("test.write");
        var executor = Executors.newFixedThreadPool(2);
        try {
            var barrier = new CyclicBarrier(2);
            Callable<AgentPlanService.PlanView> call = () -> { barrier.await(5, TimeUnit.SECONDS); return run(plan); };
            var first = executor.submit(call);
            var second = executor.submit(call);
            assertThat(first.get(5, TimeUnit.SECONDS).state()).isEqualTo(State.RUNNING);
            assertThat(second.get(5, TimeUnit.SECONDS).state()).isEqualTo(State.RUNNING);
            verify(runtime, times(1)).executePlan(any());
        } finally { executor.shutdownNow(); }
    }

    @Test
    void perUserRetentionQuotaDoesNotBlockAnotherAccountOrEvictReplayProtection() {
        when(discovery.projects(bob)).thenReturn(List.of(new ProjectSummary("p", "Project", "")));
        for (int i = 0; i < 16; i++) {
            var plan = propose("test.read");
            service.cancel(alice, plan.id());
        }
        assertThatThrownBy(() -> propose("test.read")).isInstanceOfSatisfying(ToolException.class,
                error -> assertThat(error.error().code()).isEqualTo(ToolError.Code.CAPACITY_EXCEEDED));
        assertThat(service.propose(bob,new PlanRequest(scope,List.of(step("test.read")))).state()).isEqualTo(State.AWAITING_CONFIRMATION);
        clock.advance(Duration.ofMinutes(15).plusNanos(1));
        assertThat(propose("test.read").state()).isEqualTo(State.AWAITING_CONFIRMATION);
    }

    @Test void globalRetentionRemainsBoundedAcrossDifferentAccounts() {
        when(discovery.projects(any())).thenReturn(List.of(new ProjectSummary("p", "Project", "")));
        for(int i=0;i<128;i++) {
            var user=caller("user-"+i);
            var plan=service.propose(user,new PlanRequest(scope,List.of(step("test.read"))));
            service.cancel(user,plan.id());
        }
        assertThatThrownBy(()->service.propose(alice,new PlanRequest(scope,List.of(step("test.read")))))
                .isInstanceOfSatisfying(ToolException.class,error->assertThat(error.error().code()).isEqualTo(ToolError.Code.CAPACITY_EXCEEDED));
    }

    @Test void twoAccountsCanRunIndependentlyAndCannotReadOrCancelEachOthersPlans() {
        when(discovery.projects(bob)).thenReturn(List.of(new ProjectSummary("p", "Project", "")));
        var aliceFuture=new CompletableFuture<SpecialistPlatform.PlanReport>();
        var bobFuture=new CompletableFuture<SpecialistPlatform.PlanReport>();
        when(runtime.executePlan(any())).thenAnswer(call-> {
            ApprovedPlan plan=call.getArgument(0);
            return plan.contexts().get(0).authentication().getName().equals("alice")?aliceFuture:bobFuture;
        });
        var a=service.propose(alice,new PlanRequest(scope,List.of(step("test.read"))));
        var b=service.propose(bob,new PlanRequest(scope,List.of(step("test.read"))));
        service.run(alice,a.id(),a.fingerprint(),"alice-token",null);
        service.run(bob,b.id(),b.fingerprint(),"bob-token",null);
        notFound(()->service.get(alice,b.id())); notFound(()->service.cancel(bob,a.id()));
        service.cancel(bob,b.id());
        assertThat(bobFuture.isCancelled()).isTrue(); assertThat(aliceFuture.isDone()).isFalse();
        aliceFuture.complete(new SpecialistPlatform.PlanReport(List.of(new SpecialistPlatform.StepResult(0,"test.read",Role.DISCOVERY,json.createObjectNode().put("owner","alice"),null)),List.of()));
        assertThat(service.get(alice,a.id()).state()).isEqualTo(State.COMPLETED);
        assertThat(service.get(bob,b.id()).state()).isEqualTo(State.CANCELLED);
    }

    @Test void liveFeedbackIsVisibleOnlyThroughTheOwningPlanAndStopsAfterCancellation() {
        var plan=propose("test.read"); run(plan);
        var captured=org.mockito.ArgumentCaptor.forClass(ApprovedPlan.class);
        verify(runtime).executePlan(captured.capture());
        var progress=new PlanProgress(Instant.now(),1,0,List.of(new ProgressEvent(1,Instant.now(),ProgressActor.DISCOVERY,ProgressStage.STARTED,0,"test.read","Working on the assigned step.")));
        captured.getValue().observer().accept(progress);
        assertThat(service.get(alice,plan.id()).progress()).isEqualTo(progress);
        notFound(()->service.get(bob,plan.id()));
        service.cancel(alice,plan.id());
        captured.getValue().observer().accept(progress);
        var terminal=service.get(alice,plan.id()).progress().events();
        assertThat(terminal.get(terminal.size()-1).stage()).isEqualTo(ProgressStage.CANCELLED);
    }

    @Test
    void rejectsTotalInputOverOneMegabyte() {
        Step large = new Step("test.read", 1, json.createObjectNode().put("literal", "x".repeat(600_000)));
        assertThatThrownBy(() -> service.propose(alice, new PlanRequest(scope, List.of(large, large))))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(runtime);
    }

    @Test
    void blockedValidationDoesNotHoldGlobalStoreLock() throws Exception {
        var plan = propose("test.read");
        when(discovery.projects(bob)).thenReturn(List.of(new ProjectSummary("p", "Project", "")));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            ToolCallContext context = invocation.getArgument(0);
            if (context.authentication() == alice) {
                entered.countDown();
                if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Timed out");
            }
            return null;
        }).when(bridge).preflight(any(), any(), any());
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> run(plan));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            var other = executor.submit(() -> service.propose(bob, new PlanRequest(scope, List.of(step("test.read")))));
            assertThat(other.get(2, TimeUnit.SECONDS).state()).isEqualTo(State.AWAITING_CONFIRMATION);
            release.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS).state()).isEqualTo(State.RUNNING);
        } finally { release.countDown(); executor.shutdownNow(); }
    }

    @Test
    void blockedRuntimeLaunchDoesNotHoldEntryLockAndCancelsLateAssignedFuture() throws Exception {
        var plan = propose("test.write");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(runtime.executePlan(any())).thenAnswer(invocation -> {
            entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Timed out");
            return future;
        });
        var executor = Executors.newFixedThreadPool(2);
        try {
            var launch = executor.submit(() -> run(plan));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(executor.submit(() -> run(plan)).get(2, TimeUnit.SECONDS).state()).isEqualTo(State.RUNNING);
            assertThat(executor.submit(() -> service.cancel(alice, plan.id())).get(2, TimeUnit.SECONDS).state())
                    .isEqualTo(State.CANCELLED);
            release.countDown();
            assertThat(launch.get(5, TimeUnit.SECONDS).state()).isEqualTo(State.CANCELLED);
            assertThat(future).isCancelled();
            verify(runtime, times(1)).executePlan(any());
        } finally { release.countDown(); executor.shutdownNow(); }
    }

    private Step step(String name) { return new Step(name, 1, json.createObjectNode().put("literal", "value")); }
    private AgentPlanService.PlanView propose(String name) { return service.propose(alice, new PlanRequest(scope, List.of(step(name)))); }
    private AgentPlanService.PlanView run(AgentPlanService.PlanView plan) { return run(plan, plan.fingerprint()); }
    private AgentPlanService.PlanView run(AgentPlanService.PlanView plan, String fingerprint) {
        return service.run(alice, plan.id(), fingerprint, "header-jwt", "header-tgt");
    }
    private static Authentication caller(String name) { return UsernamePasswordAuthenticationToken.authenticated(name, "secret", List.of()); }
    private static void notFound(org.assertj.core.api.ThrowableAssert.ThrowingCallable operation) {
        assertThatThrownBy(operation).isInstanceOfSatisfying(ResponseStatusException.class,
                error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }
    private static final class MutableClock extends Clock {
        private Instant now = Instant.now();
        void advance(Duration duration) { now = now.plus(duration); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
    }
}
