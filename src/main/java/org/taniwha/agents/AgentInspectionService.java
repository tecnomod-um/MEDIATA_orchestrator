package org.taniwha.agents;

import jakarta.annotation.PreDestroy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import org.taniwha.tools.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import static org.taniwha.agents.AgentActionContracts.*;

/** Short-lived, caller-owned executions. Neither credentials nor clinical records are stored here. */
@Service
@ConditionalOnProperty(name = "mediata.agents.enabled", havingValue = "true")
public class AgentInspectionService {
    private static final int RETAINED_LIMIT = 128;
    private static final Duration RETENTION = Duration.ofMinutes(15);
    private final JadeDemoRuntime runtime;
    private final ToolAccess access;
    private final DiscoveryTools discovery;
    private final Clock clock;
    private final LinkedHashMap<String, Execution> executions = new LinkedHashMap<>();

    @org.springframework.beans.factory.annotation.Autowired
    public AgentInspectionService(JadeDemoRuntime runtime, ToolAccess access, DiscoveryTools discovery) {
        this(runtime, access, discovery, Clock.systemUTC());
    }

    AgentInspectionService(JadeDemoRuntime runtime, ToolAccess access, DiscoveryTools discovery, Clock clock) {
        this.runtime = runtime; this.access = access; this.discovery = discovery; this.clock = clock;
    }

    public synchronized Inspection start(Authentication caller, Submission request) {
        access.requireUser(caller);
        if (request == null) throw new IllegalArgumentException("An inspection request is required");
        requireProject(caller, request.projectId());
        prune();
        if (executions.values().stream().anyMatch(e -> e.owner.equals(caller.getName()) && e.running()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "An inspection is already running");
        if (executions.size() >= RETAINED_LIMIT) {
            var oldest = executions.entrySet().stream().filter(e -> !e.getValue().running()).findFirst();
            if (oldest.isPresent()) executions.remove(oldest.get().getKey());
            else throw new ToolException(ToolError.Code.CAPACITY_EXCEEDED, "Inspections are busy",
                    ToolError.Retry.SAFE_TO_RETRY, ToolError.Outcome.NOT_STARTED);
        }
        var future = runtime.inspect(caller, new AgentContracts.InspectionRequest(request.projectId(), request.maxNodes()));
        var view = new Inspection(UUID.randomUUID().toString(), "inspect-project", request.projectId(),
                State.RUNNING, clock.instant(), null, null, null);
        var execution = new Execution(caller.getName(), view, future);
        executions.put(view.id(), execution);
        future.whenComplete((report, failure) -> execution.complete(report, failure, clock.instant()));
        return execution.snapshot();
    }

    public synchronized Inspection get(Authentication caller, String id) {
        return owned(caller, id).snapshot();
    }

    public synchronized Inspection cancel(Authentication caller, String id) {
        var execution = owned(caller, id);
        execution.cancel(clock.instant());
        return execution.snapshot();
    }

    private Execution owned(Authentication caller, String id) {
        access.requireUser(caller);
        prune();
        var execution = executions.get(id);
        if (execution == null || !execution.owner.equals(caller.getName()))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Inspection not found");
        requireProject(caller, execution.view.projectId());
        return execution;
    }

    private void requireProject(Authentication caller, String projectId) {
        if (discovery.projects(caller).stream().noneMatch(p -> p.id().equals(projectId)))
            throw new AccessDeniedException("Project access denied");
    }

    private void prune() {
        var cutoff = clock.instant().minus(RETENTION);
        executions.values().removeIf(e -> !e.running() && e.view.finishedAt().isBefore(cutoff));
    }

    @PreDestroy
    public synchronized void close() {
        executions.values().forEach(e -> e.cancel(clock.instant()));
        executions.clear();
    }

    private static final class Execution {
        final String owner;
        final CompletableFuture<AgentContracts.InspectionReport> future;
        volatile Inspection view;
        Execution(String owner, Inspection view, CompletableFuture<AgentContracts.InspectionReport> future) {
            this.owner = owner; this.view = view; this.future = future;
        }
        boolean running() { return view.state() == State.RUNNING; }
        Inspection snapshot() {
            var current=view;
            var progress=AgentFeedbackFuture.progress(future);
            if(progress==null) return current;
            return new Inspection(current.id(),current.action(),current.projectId(),current.state(),current.startedAt(),
                    current.finishedAt(),current.report(),current.error(),progress);
        }
        synchronized void complete(AgentContracts.InspectionReport report, Throwable failure, Instant at) {
            if (!running()) return;
            if (failure instanceof CompletionException && failure.getCause() != null) failure = failure.getCause();
            var error = failure == null ? null : ToolErrors.classify(failure, false).error();
            State state = failure != null ? State.FAILED
                    : report.state() == AgentContracts.RunState.COMPLETED ? State.COMPLETED : State.PARTIAL;
            view = new Inspection(view.id(), view.action(), view.projectId(), state, view.startedAt(), at, report, error);
        }
        synchronized void cancel(Instant at) {
            if (!running()) return;
            view = new Inspection(view.id(), view.action(), view.projectId(), State.CANCELLED, view.startedAt(), at, null, null);
            future.cancel(true);
        }
    }
}
