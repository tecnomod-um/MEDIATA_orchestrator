package org.taniwha.agents.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.taniwha.agents.JadeDemoRuntime;
import org.taniwha.tools.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static org.taniwha.agents.platform.PlatformContracts.*;

/** Host-owned literal plans. Approval and credentials never enter the public plan representation. */
@Service
@ConditionalOnProperty(name = "mediata.agents.enabled", havingValue = "true")
public class AgentPlanService {
    private static final Duration DRAFT_TTL = Duration.ofMinutes(5);
    private static final Duration RETENTION = Duration.ofMinutes(15);
    private static final Duration EXECUTION_TTL = Duration.ofSeconds(30);
    private static final int MAX_RETAINED_PER_USER = 16;
    private static final int MAX_RETAINED_GLOBAL = 128;
    private final JadeDemoRuntime runtime;
    private final AgentToolBridge bridge;
    private final ToolAccess access;
    private final DiscoveryTools discovery;
    private final ObjectMapper json;
    private final Clock clock;
    private final Map<String, Entry> plans = new LinkedHashMap<>();
    private boolean closed;

    @Autowired
    public AgentPlanService(JadeDemoRuntime runtime, AgentToolBridge bridge, ToolAccess access,
                            DiscoveryTools discovery, ObjectMapper json) {
        this(runtime, bridge, access, discovery, json, Clock.systemUTC());
    }

    AgentPlanService(JadeDemoRuntime runtime, AgentToolBridge bridge, ToolAccess access,
                     DiscoveryTools discovery, ObjectMapper json, Clock clock) {
        this.runtime = runtime; this.bridge = bridge; this.access = access;
        this.discovery = discovery; this.json = json; this.clock = clock;
    }

    public PlanView propose(Authentication caller, PlanRequest request) {
        access.requireUser(caller);
        if (request == null || request.scope() == null || request.steps() == null
                || request.steps().isEmpty() || request.steps().size() > 12)
            throw new IllegalArgumentException("A scope and one to twelve steps are required");
        requireScope(caller, request.scope());
        List<Step> steps = request.steps().stream().map(step -> copy(bridge.normalize(step))).toList();
        if (json.valueToTree(new PlanRequest(request.scope(), steps)).toString()
                .getBytes(StandardCharsets.UTF_8).length > MAX_INPUT_BYTES)
            throw new IllegalArgumentException("Total plan input exceeds 1 MB");
        validate(ToolCallContext.readOnly(caller), request.scope(), steps);
        var now = clock.instant();
        var view = new PlanView(UUID.randomUUID().toString(), fingerprint(request.scope(), steps),
                request.scope(), steps, State.AWAITING_CONFIRMATION, now.plus(DRAFT_TTL), true, null, null, null,
                new PlanProgress(now,steps.size(),0,List.of(new ProgressEvent(0,now,ProgressActor.SYSTEM,ProgressStage.PLANNED,-1,null,"Plan prepared. Waiting for confirmation."))));
        synchronized (plans) {
            prune();
            if (closed) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Agent plans are unavailable");
            if (plans.values().stream().anyMatch(e -> e.owner.equals(caller.getName()) && active(e.view)))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "A plan is already active");
            // Do not evict replay protection before its retention deadline.
            if (plans.values().stream().filter(e -> e.owner.equals(caller.getName())).count() >= MAX_RETAINED_PER_USER)
                throw new ToolException(ToolError.Code.CAPACITY_EXCEEDED,
                        "Your recent-plan limit has been reached; wait for older results to expire",
                        ToolError.Retry.SAFE_TO_RETRY, ToolError.Outcome.NOT_STARTED);
            if (plans.size() >= MAX_RETAINED_GLOBAL) throw new ToolException(ToolError.Code.CAPACITY_EXCEEDED,
                    "Agent plans are busy", ToolError.Retry.SAFE_TO_RETRY, ToolError.Outcome.NOT_STARTED);
            plans.put(view.id(), new Entry(caller.getName(), view));
        }
        return snapshot(view);
    }

    public PlanView run(Authentication caller, String id, String fingerprint, String userToken, String kerberosTgt) {
        Entry entry = owned(caller, id);
        requireScope(caller, entry.view.scope());
        validate(ToolCallContext.readOnly(caller), entry.view.scope(), entry.view.steps());
        ApprovedPlan approved;
        synchronized (entry) {
            if (fingerprint == null || !entry.view.fingerprint().equals(fingerprint))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Plan fingerprint does not match");
            if (entry.view.state() != State.AWAITING_CONFIRMATION) return snapshot(entry.view);
            if (!clock.instant().isBefore(entry.view.expiresAt()))
                throw new ResponseStatusException(HttpStatus.GONE, "Plan expired");
            List<ToolCallContext> contexts = new ArrayList<>();
            for (int i = 0; i < entry.view.steps().size(); i++) {
                Step step = entry.view.steps().get(i);
                var context = new ToolCallContext(caller, userToken, kerberosTgt, id + "-" + i, Set.of());
                if (mutation(bridge.describe(step).effect()))
                    context = context.withApproval(step.tool(), step.version(), bridge.approvalInput(step), EXECUTION_TTL);
                contexts.add(context);
            }
            approved = new ApprovedPlan(id, entry.view.scope(), copySteps(entry.view.steps()),
                    List.copyOf(contexts), clock.instant().plus(EXECUTION_TTL), progress -> updateProgress(entry,progress));
            entry.view = transition(entry.view, State.RUNNING, null, null, null);
        }
        try {
            var future = Objects.requireNonNull(runtime.executePlan(approved));
            boolean cancelled;
            synchronized (entry) {
                entry.future = future;
                cancelled = entry.view.state() == State.CANCELLED;
            }
            future.whenComplete((report, failure) -> complete(entry, report, failure));
            if (cancelled) future.cancel(true);
        } catch (RuntimeException failure) {
            complete(entry, null, failure);
        }
        synchronized (entry) { return snapshot(entry.view); }
    }

    public PlanView get(Authentication caller, String id) {
        Entry entry = owned(caller, id);
        // Scope and step inputs are immutable; database checks must not block live progress delivery.
        requireScope(caller, entry.view.scope());
        validate(ToolCallContext.readOnly(caller), entry.view.scope(), entry.view.steps());
        return snapshot(entry.view);
    }

    public PlanView cancel(Authentication caller, String id) {
        Entry entry = owned(caller, id);
        requireScope(caller, entry.view.scope());
        CompletableFuture<?> future;
        PlanView view;
        synchronized (entry) {
            future = cancel(entry);
            view = snapshot(entry.view);
        }
        if (future != null) future.cancel(true);
        return view;
    }

    private void requireScope(Authentication caller, Scope scope) {
        if (scope == null || scope.kind() == null) throw new IllegalArgumentException("Scope is required");
        if (scope.kind() == ScopeKind.GLOBAL) access.requireAdmin(caller);
        else if (scope.projectId() == null || discovery.projects(caller).stream()
                .noneMatch(project -> scope.projectId().equals(project.id())))
            throw new AccessDeniedException("Project access denied");
    }

    private void validate(ToolCallContext context, Scope scope, List<Step> steps) {
        for (Step step : steps) {
            if (!bridge.describe(step).enabled()) throw new ToolException(ToolError.Code.CAPABILITY_DISABLED,
                    "A plan capability is disabled", ToolError.Retry.NEVER, ToolError.Outcome.NOT_STARTED);
            bridge.preflight(context, scope, copy(step));
        }
    }

    private Entry owned(Authentication caller, String id) {
        access.requireUser(caller);
        synchronized (plans) {
            prune();
            Entry entry = plans.get(id);
            if (entry == null || !entry.owner.equals(caller.getName()))
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Plan not found");
            return entry;
        }
    }

    private void prune() {
        Instant now = clock.instant();
        plans.values().removeIf(entry -> {
            PlanView view = entry.view;
            return view.state() == State.AWAITING_CONFIRMATION ? !now.isBefore(view.expiresAt())
                    : view.finishedAt() != null && now.isAfter(view.finishedAt().plus(RETENTION));
        });
    }

    private void complete(Entry entry, SpecialistPlatform.PlanReport report, Throwable failure) {
        synchronized (entry) {
            if (entry.view.state() != State.RUNNING) return;
            while (failure instanceof CompletionException && failure.getCause() != null) failure = failure.getCause();
            if (failure == null && report == null) failure = new IllegalStateException("Missing plan report");
            ToolError error = failure == null ? null : ToolErrors.classify(failure,
                    entry.view.steps().stream().anyMatch(s -> mutation(bridge.describe(s).effect()))).error();
            boolean submitted=report!=null && report.steps().stream().anyMatch(step->step.error()==null && step.result()!=null
                    && step.result().path("accepted").asBoolean(false) && step.result().path("jobId").isTextual()
                    && !step.result().path("jobId").asText().isBlank()
                    && bridge.describe(entry.view.steps().get(step.index())).execution()==ToolOperation.Execution.OPTIONAL_JOB);
            boolean failed = error != null || report.steps().stream().anyMatch(step -> step.error() != null)
                    || !submitted && report.steps().size() != entry.view.steps().size();
            entry.view = transition(entry.view, failed ? State.FAILED : submitted ? State.SUBMITTED : State.COMPLETED,
                    clock.instant(), report, error);
        }
    }

    private void updateProgress(Entry entry,PlanProgress progress) {
        synchronized(entry) {
            if(entry.view.state()!=State.RUNNING || progress.totalSteps()!=entry.view.steps().size()) return;
            var view=entry.view;
            entry.view=new PlanView(view.id(),view.fingerprint(),view.scope(),view.steps(),view.state(),view.expiresAt(),
                    view.requiresApproval(),view.finishedAt(),view.report(),view.error(),progress);
        }
    }

    private CompletableFuture<?> cancel(Entry entry) {
        if (!active(entry.view)) return null;
        entry.view = transition(entry.view, State.CANCELLED, clock.instant(), null, null);
        return entry.future;
    }

    @PreDestroy
    public void close() {
        List<Entry> entries;
        synchronized (plans) { closed = true; entries = List.copyOf(plans.values()); plans.clear(); }
        for (Entry entry : entries) {
            CompletableFuture<?> future;
            synchronized (entry) { future = cancel(entry); }
            if (future != null) future.cancel(true);
        }
    }

    private static boolean active(PlanView view) {
        return view.state() == State.RUNNING || view.state() == State.AWAITING_CONFIRMATION;
    }

    private static boolean mutation(ToolOperation.Effect effect) {
        return effect == ToolOperation.Effect.WRITE || effect == ToolOperation.Effect.START_PROCESSING;
    }

    private static Step copy(Step step) { return new Step(step.tool(), step.version(), step.input().deepCopy()); }
    private static List<Step> copySteps(List<Step> steps) { return steps.stream().map(AgentPlanService::copy).toList(); }

    private String fingerprint(Scope scope, List<Step> steps) {
        JsonNode tree = json.valueToTree(new PlanRequest(scope, steps));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical(tree).toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private JsonNode canonical(JsonNode node) {
        if (node.isObject()) {
            var fields = new TreeMap<String, JsonNode>();
            node.fields().forEachRemaining(field -> fields.put(field.getKey(), canonical(field.getValue())));
            var result = json.createObjectNode(); fields.forEach(result::set); return result;
        }
        if (node.isArray()) { var result = json.createArrayNode(); node.forEach(item -> result.add(canonical(item))); return result; }
        return node;
    }

    private PlanView snapshot(PlanView view) {
        return new PlanView(view.id(), view.fingerprint(), view.scope(), copySteps(view.steps()), view.state(),
                view.expiresAt(), view.requiresApproval(), view.finishedAt(),
                view.report() == null ? null : json.convertValue(json.valueToTree(view.report()), SpecialistPlatform.PlanReport.class), view.error(),view.progress());
    }

    private static PlanView transition(PlanView view, State state, Instant finishedAt,
                                       SpecialistPlatform.PlanReport report, ToolError error) {
        return new PlanView(view.id(), view.fingerprint(), view.scope(), view.steps(), state,
                finishedAt == null ? view.expiresAt() : finishedAt.plus(RETENTION),
                view.requiresApproval(), finishedAt, report, error, terminalProgress(view,state));
    }

    private static PlanProgress terminalProgress(PlanView view,State state) {
        var stage=switch(state) {
            case COMPLETED -> ProgressStage.COMPLETED;
            case SUBMITTED -> ProgressStage.SUBMITTED;
            case FAILED -> ProgressStage.FAILED;
            case CANCELLED -> ProgressStage.CANCELLED;
            default -> null;
        };
        if(stage==null || view.progress()==null) return view.progress();
        var previous=view.progress();
        if(!previous.events().isEmpty() && previous.events().get(previous.events().size()-1).stage()==stage) return previous;
        var events=new ArrayList<>(previous.events());
        var now=Instant.now();
        String message=switch(state) {
            case COMPLETED -> "Plan completed.";
            case SUBMITTED -> "Remote processing was accepted; completion has not been confirmed.";
            case CANCELLED -> "Further delegation stopped. Remote work may still be running.";
            default -> "Plan stopped. Check the outcome of any in-flight work before retrying.";
        };
        if(events.size()==64) events.remove(0);
        long sequence=events.isEmpty()?0:events.get(events.size()-1).sequence()+1;
        events.add(new ProgressEvent(sequence,now,ProgressActor.SYSTEM,stage,-1,null,message));
        return new PlanProgress(now,previous.totalSteps(),previous.completedSteps(),events);
    }

    public enum State { AWAITING_CONFIRMATION, RUNNING, SUBMITTED, COMPLETED, FAILED, CANCELLED }
    public record PlanView(String id, String fingerprint, Scope scope, List<Step> steps, State state,
                           Instant expiresAt, boolean requiresApproval, Instant finishedAt,
                           SpecialistPlatform.PlanReport report, ToolError error,PlanProgress progress) { }

    private static final class Entry {
        final String owner;
        volatile PlanView view;
        CompletableFuture<SpecialistPlatform.PlanReport> future;
        Entry(String owner, PlanView view) { this.owner = owner; this.view = view; }
    }
}
