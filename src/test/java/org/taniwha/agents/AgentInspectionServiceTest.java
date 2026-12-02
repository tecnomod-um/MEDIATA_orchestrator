package org.taniwha.agents;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;
import org.taniwha.dto.SystemCapabilitiesDTO;
import org.taniwha.tools.*;
import org.taniwha.tools.dto.DiscoveryToolContracts.ProjectSummary;

import java.time.*;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.taniwha.agents.AgentActionContracts.*;

class AgentInspectionServiceTest {
    private final JadeDemoRuntime runtime = mock(JadeDemoRuntime.class);
    private final ToolAccess access = new ToolAccess(null, null);
    private final DiscoveryTools discovery = mock(DiscoveryTools.class);
    private final MutableClock clock = new MutableClock();
    private final AgentInspectionService service = new AgentInspectionService(runtime, access, discovery, clock);
    private final Authentication alice = caller("alice");
    private final CompletableFuture<AgentContracts.InspectionReport> future = new CompletableFuture<>();

    @AfterEach
    void close() { service.close(); }

    @Test
    void publishesOnlyTheOwnersLiveActivityAndFreezesItOnCancellation() {
        allow(alice);
        var tracked=new AgentFeedbackFuture<AgentContracts.InspectionReport>(5);
        when(runtime.inspect(eq(alice),any())).thenReturn(tracked);
        var started=service.start(alice,new Submission("project-1",1));
        tracked.event(org.taniwha.agents.platform.PlatformContracts.ProgressStage.STARTED,"nodes.metadata","Working");
        assertThat(service.get(alice,started.id()).progress().events()).hasSize(2);
        assertNotFound(()->service.get(caller("bob"),started.id()));
        var stopped=service.cancel(alice,started.id());
        tracked.event(org.taniwha.agents.platform.PlatformContracts.ProgressStage.COMPLETED,"nodes.metadata","Late result");
        assertThat(service.get(alice,started.id()).progress()).isEqualTo(stopped.progress());
    }

    @Test
    void rejectsSubmissionWithoutProjectAccessOrAuthentication() {
        assertThatThrownBy(() -> service.start(alice, new Submission("project-1", 1)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.start(null, new Submission("project-1", 1)))
                .isInstanceOf(org.springframework.security.core.AuthenticationException.class);
        verifyNoInteractions(runtime);
    }

    @Test
    void hidesExecutionsFromOtherOwnersAndUnknownIds() {
        var started = start();
        var bob = caller("bob");
        assertNotFound(() -> service.get(bob, started.id()));
        assertNotFound(() -> service.cancel(bob, started.id()));
        assertNotFound(() -> service.get(alice, "unknown"));
        assertNotFound(() -> service.cancel(alice, "unknown"));
        verify(discovery, never()).projects(bob);
        assertThat(future).isNotCancelled();
    }

    @Test
    void rechecksProjectAccessOnPollingAndCancellationIncludingTerminalResults() {
        var started = start();
        when(discovery.projects(alice)).thenReturn(List.of());
        assertThatThrownBy(() -> service.get(alice, started.id())).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.cancel(alice, started.id())).isInstanceOf(AccessDeniedException.class);
        assertThat(future).isNotCancelled();
        future.complete(report(AgentContracts.RunState.COMPLETED));
        assertThatThrownBy(() -> service.get(alice, started.id())).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.cancel(alice, started.id())).isInstanceOf(AccessDeniedException.class);
        allow(alice);
        assertThat(service.get(alice, started.id()).state()).isEqualTo(State.COMPLETED);
    }

    @ParameterizedTest
    @EnumSource(AgentContracts.RunState.class)
    void publishesCompletedAndPartialReportsAndLeavesTerminalCancellationUnchanged(AgentContracts.RunState state) {
        var started = start();
        assertThat(started.state()).isEqualTo(State.RUNNING);
        assertThat(started.startedAt()).isEqualTo(clock.instant());
        assertThat(started.finishedAt()).isNull();
        clock.advance(Duration.ofSeconds(2));
        var report = report(state);
        future.complete(report);
        var terminal = service.get(alice, started.id());
        assertThat(terminal.state().name()).isEqualTo(state.name());
        assertThat(terminal.report()).isSameAs(report);
        assertThat(terminal.error()).isNull();
        assertThat(terminal.finishedAt()).isEqualTo(clock.instant());
        assertThat(service.cancel(alice, started.id())).isSameAs(terminal);
    }

    @Test
    void unwrapsFailuresAndDoesNotExposeRawExceptionSecrets() {
        var started = start();
        future.completeExceptionally(new CompletionException(new AccessDeniedException("password=secret; clinical-record")));
        var failed = service.get(alice, started.id());
        assertThat(failed.state()).isEqualTo(State.FAILED);
        assertThat(failed.report()).isNull();
        assertThat(failed.error().code()).isEqualTo(ToolError.Code.ACCESS_DENIED);
        assertThat(failed.error().message()).isEqualTo("This operation is not authorized");
        assertThat(failed.error().diagnosticId()).isNotBlank();
        assertThat(failed.toString()).doesNotContain("secret", "clinical-record");
    }

    @Test
    void sanitizesUnexpectedFailures() {
        var started = start();
        future.completeExceptionally(new IllegalStateException("token=secret"));
        var failed = service.get(alice, started.id());
        assertThat(failed.state()).isEqualTo(State.FAILED);
        assertThat(failed.error().code()).isEqualTo(ToolError.Code.INTERNAL_ERROR);
        assertThat(failed.error().message()).isEqualTo("The tool operation failed");
        assertThat(failed.toString()).doesNotContain("token=secret");
    }

    @Test
    void cancellationIsIdempotentAndCannotBeOverwrittenByLateCompletion() {
        var started = start();
        var cancelled = service.cancel(alice, started.id());
        assertThat(cancelled.state()).isEqualTo(State.CANCELLED);
        assertThat(future).isCancelled();
        assertThat(future.complete(report(AgentContracts.RunState.COMPLETED))).isFalse();
        clock.advance(Duration.ofMinutes(1));
        assertThat(service.cancel(alice, started.id())).isSameAs(cancelled);
        assertThat(service.get(alice, started.id())).isSameAs(cancelled);
        assertThat(cancelled.report()).isNull();
        assertThat(cancelled.error()).isNull();
    }

    @Test
    void concurrentCompletionAndCancellationAlwaysLeaveOneStableTerminalResult() throws Exception {
        var started = start();
        var barrier = new CyclicBarrier(2);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var completion = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                future.complete(report(AgentContracts.RunState.COMPLETED));
                return null;
            });
            var cancellation = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return service.cancel(alice, started.id());
            });
            completion.get(5, TimeUnit.SECONDS);
            cancellation.get(5, TimeUnit.SECONDS);
            var terminal = service.get(alice, started.id());
            assertThat(terminal.state()).isIn(State.COMPLETED, State.CANCELLED);
            assertThat(terminal.finishedAt()).isNotNull();
            assertThat(terminal.error()).isNull();
            assertThat(terminal.report() != null).isEqualTo(terminal.state() == State.COMPLETED);
            assertThat(service.cancel(alice, started.id())).isSameAs(terminal);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void limitsActiveExecutionsPerCallerButAllowsOtherCallersAndNewWorkAfterCancellation() {
        var started = start();
        assertThatThrownBy(() -> service.start(caller("alice"), new Submission("project-1", 2)))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        var bob = caller("bob");
        allow(bob);
        when(runtime.inspect(eq(bob), any())).thenReturn(new CompletableFuture<>());
        assertThat(service.start(bob, new Submission("project-1", 1)).state()).isEqualTo(State.RUNNING);
        service.cancel(alice, started.id());
        when(runtime.inspect(eq(alice), any())).thenReturn(new CompletableFuture<>());
        assertThat(service.start(alice, new Submission("project-1", 1)).state()).isEqualTo(State.RUNNING);
        verify(runtime, times(3)).inspect(any(), any());
    }

    @Test
    void retentionStartsAtCompletionAndExpiresOnlyAfterFifteenMinutes() {
        var started = start();
        clock.advance(Duration.ofHours(1));
        assertThat(service.get(alice, started.id()).state()).isEqualTo(State.RUNNING);
        future.complete(report(AgentContracts.RunState.COMPLETED));
        clock.advance(Duration.ofMinutes(15));
        assertThat(service.get(alice, started.id()).state()).isEqualTo(State.COMPLETED);
        clock.advance(Duration.ofNanos(1));
        assertNotFound(() -> service.get(alice, started.id()));
    }

    @Test
    void closeCancelsPendingWorkAndRemovesExecutions() {
        var started = start();
        service.close();
        assertThat(future).isCancelled();
        assertNotFound(() -> service.get(alice, started.id()));
        service.close();
    }

    private Inspection start() {
        allow(alice);
        when(runtime.inspect(eq(alice), any())).thenReturn(future);
        var started = service.start(alice, new Submission(" project-1 ", 2));
        verify(runtime).inspect(same(alice), eq(new AgentContracts.InspectionRequest("project-1", 2)));
        return started;
    }

    private void allow(Authentication caller) {
        when(discovery.projects(caller)).thenReturn(List.of(new ProjectSummary("project-1", "Project", "Description")));
    }

    private static Authentication caller(String name) {
        return UsernamePasswordAuthenticationToken.authenticated(name, "secret", List.of());
    }

    private static AgentContracts.InspectionReport report(AgentContracts.RunState state) {
        return new AgentContracts.InspectionReport("conversation", state, new SystemCapabilitiesDTO(true, false),
                List.of(), List.of(), List.of(), List.of());
    }

    private static void assertNotFound(org.assertj.core.api.ThrowableAssert.ThrowingCallable operation) {
        assertThatThrownBy(operation).isInstanceOfSatisfying(ResponseStatusException.class,
                ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-12-01T00:00:00Z");
        void advance(Duration duration) { now = now.plus(duration); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
    }
}
