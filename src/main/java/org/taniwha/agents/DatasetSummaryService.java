package org.taniwha.agents;

import jakarta.annotation.PreDestroy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.taniwha.tools.*;
import org.taniwha.tools.dto.DiscoveryToolContracts.NodeQuery;
import org.taniwha.tools.dto.NodeToolContracts.*;
import org.taniwha.tools.dto.NodeToolContracts;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import static org.taniwha.agents.AgentActionContracts.State;

@Service
@ConditionalOnProperty(name="mediata.agents.enabled",havingValue="true")
public class DatasetSummaryService {
    public record DatasetChoice(String nodeId,String nodeName,String fileName,long sizeBytes) { }
    public record Execution(String id,String action,String projectId,State state,Instant startedAt,
                            Instant finishedAt,DatasetSummaryContracts.Report report,ToolError error,
                            org.taniwha.agents.platform.PlatformContracts.PlanProgress progress) {
        public Execution(String id,String action,String projectId,State state,Instant startedAt,Instant finishedAt,
                         DatasetSummaryContracts.Report report,ToolError error) {
            this(id,action,projectId,state,startedAt,finishedAt,report,error,null);
        }
    }
    private final JadeDemoRuntime runtime;
    private final DatasetSummaryPolicy policy;
    private final DiscoveryTools discovery;
    private final NodeFileTools files;
    private final ToolAccess access;
    private final LinkedHashMap<String,Task> tasks=new LinkedHashMap<>();

    public DatasetSummaryService(JadeDemoRuntime runtime,DatasetSummaryPolicy policy,DiscoveryTools discovery,
                                 NodeFileTools files,ToolAccess access) {
        this.runtime=runtime; this.policy=policy; this.discovery=discovery; this.files=files; this.access=access;
    }

    public List<DatasetChoice> datasets(ToolCallContext context,String projectId) {
        requireProject(context.authentication(),projectId);
        var choices=new ArrayList<DatasetChoice>();
        for(var node:discovery.nodes(context.authentication(),new NodeQuery(projectId)).stream().limit(3).toList()) {
            for(var file:files.list(context,new FilesQuery(new Node(node.nodeId(),projectId),Category.DATASETS)).stream().limit(100).toList())
                choices.add(new DatasetChoice(node.nodeId(),node.name(),NodeToolContracts.fileName(file.name()),file.sizeBytes()));
        }
        return List.copyOf(choices);
    }

    public Execution start(ToolCallContext context,DatasetSummaryContracts.Request request) {
        if(request==null) throw new IllegalArgumentException("Summary request required");
        var caller=context.authentication();
        requireProject(caller,request.projectId());
        access.requireProjectNode(caller,request.projectId(),request.nodeId());
        var node=new Node(request.nodeId(),request.projectId());
        // Node I/O must not block other callers from polling or cancelling their tasks.
        if(files.list(context,new FilesQuery(node,Category.DATASETS)).stream().noneMatch(f->request.fileName().equals(f.name())))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Dataset not found");
        synchronized(this) {
        prune();
        if(tasks.values().stream().anyMatch(t->t.owner.equals(caller.getName()) && t.running()))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"A dataset summary is already running");
        if(tasks.size()>=128) {
            var oldest=tasks.entrySet().stream().filter(e->!e.getValue().running()).findFirst();
            if(oldest.isEmpty()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Dataset summaries are busy");
            tasks.remove(oldest.get().getKey());
        }
        var future=runtime.summarize(context,request,policy);
        var task=new Task(caller.getName(),request,new Execution(UUID.randomUUID().toString(),"summarize-dataset",
                request.projectId(),State.RUNNING,Instant.now(),null,null,null),future);
        tasks.put(task.view.id(),task);
        future.whenComplete(task::complete);
        return task.snapshot();
        }
    }

    public synchronized Execution get(Authentication caller,String id) { return owned(caller,id).snapshot(); }
    public synchronized Execution cancel(Authentication caller,String id) {
        var task=owned(caller,id); task.cancel(); return task.snapshot();
    }
    private Task owned(Authentication caller,String id) {
        access.requireUser(caller); prune();
        var task=tasks.get(id);
        if(task==null || !task.owner.equals(caller.getName())) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Summary not found");
        requireProject(caller,task.request.projectId());
        access.requireProjectNode(caller,task.request.projectId(),task.request.nodeId());
        return task;
    }
    private void requireProject(Authentication caller,String projectId) {
        access.requireUser(caller);
        if(projectId==null || projectId.isBlank() || discovery.projects(caller).stream().noneMatch(p->p.id().equals(projectId)))
            throw new AccessDeniedException("Project access denied");
    }
    private void prune() { var cutoff=Instant.now().minusSeconds(900); tasks.values().removeIf(t->!t.running() && t.view.finishedAt().isBefore(cutoff)); }
    @PreDestroy public synchronized void close() { tasks.values().forEach(Task::cancel); tasks.clear(); }

    private static final class Task {
        final String owner;
        final DatasetSummaryContracts.Request request;
        final CompletableFuture<DatasetSummaryContracts.Report> future;
        volatile Execution view;
        Task(String owner,DatasetSummaryContracts.Request request,Execution view,CompletableFuture<DatasetSummaryContracts.Report> future) {
            this.owner=owner; this.request=request; this.view=view; this.future=future;
        }
        boolean running() { return view.state()==State.RUNNING; }
        Execution snapshot() {
            var current=view;
            var progress=AgentFeedbackFuture.progress(future);
            if(progress==null) return current;
            return new Execution(current.id(),current.action(),current.projectId(),current.state(),current.startedAt(),
                    current.finishedAt(),current.report(),current.error(),progress);
        }
        synchronized void complete(DatasetSummaryContracts.Report report,Throwable failure) {
            if(!running()) return;
            if(failure instanceof CompletionException && failure.getCause()!=null) failure=failure.getCause();
            view=new Execution(view.id(),view.action(),view.projectId(),failure==null?State.COMPLETED:State.FAILED,
                    view.startedAt(),Instant.now(),report,failure==null?null:ToolErrors.classify(failure,false).error());
        }
        synchronized void cancel() {
            if(!running()) return;
            view=new Execution(view.id(),view.action(),view.projectId(),State.CANCELLED,view.startedAt(),Instant.now(),null,null);
            future.cancel(true);
        }
    }
}
