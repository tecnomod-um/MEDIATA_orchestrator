package org.taniwha.agents.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jade.core.AID;
import jade.core.Agent;
import jade.core.behaviours.CyclicBehaviour;
import jade.core.behaviours.TickerBehaviour;
import jade.domain.DFService;
import jade.domain.FIPAAgentManagement.DFAgentDescription;
import jade.domain.FIPAAgentManagement.ServiceDescription;
import jade.domain.FIPANames;
import jade.lang.acl.ACLMessage;
import jade.wrapper.AgentContainer;
import jade.wrapper.AgentController;
import org.taniwha.agents.AgentContracts.MessageTrace;
import org.taniwha.agents.platform.PlatformContracts.*;
import org.taniwha.tools.*;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** Host-only plan state; ACL carries only opaque references, never tool payloads or credentials. */
public final class SpecialistPlatform implements AutoCloseable {
    private static final String ONTOLOGY="mediata-specialists-v1", PROOF="mediata-task-proof";
    private static final int CAPACITY=8, MAX_BYTES=2*1024*1024;
    private final AgentContainer container;
    private final AgentToolBridge bridge;
    private final SpecialistRolePolicy roles;
    private final ObjectMapper json;
    private final ThreadPoolExecutor workers;
    private final org.taniwha.agents.mcp.McpAgentClient mcp;
    private final String namespace="specialist-"+UUID.randomUUID();
    private final Map<Role,Specialist> specialists=new EnumMap<>(Role.class);
    private final List<AgentController> permanent=new ArrayList<>();
    private final ConcurrentMap<String,Session> sessions=new ConcurrentHashMap<>();
    private boolean running, closed;

    public SpecialistPlatform(AgentContainer container,AgentToolBridge bridge,SpecialistRolePolicy roles,
                              ObjectMapper json,ThreadPoolExecutor workers) {
        this(container,bridge,roles,json,workers,null);
    }

    public SpecialistPlatform(AgentContainer container,AgentToolBridge bridge,SpecialistRolePolicy roles,
                              ObjectMapper json,ThreadPoolExecutor workers,org.taniwha.agents.mcp.McpAgentClient mcp) {
        this.container=Objects.requireNonNull(container); this.bridge=Objects.requireNonNull(bridge);
        this.roles=Objects.requireNonNull(roles); this.json=Objects.requireNonNull(json);
        this.workers=Objects.requireNonNull(workers);
        this.mcp=mcp;
    }

    public record StepResult(int index,String tool,Role role,JsonNode result,ToolError error) { }
    public record PlanReport(List<StepResult> steps,List<MessageTrace> messages) {
        public PlanReport { steps=List.copyOf(steps); messages=List.copyOf(messages); }
    }

    public synchronized void start() {
        if(running) return;
        if(closed) throw unavailable();
        try {
            for(Role role:Role.values()) {
                var specialist=new Specialist(role); specialists.put(role,specialist);
                var controller=container.acceptNewAgent(namespace+"-"+role.name(),specialist);
                permanent.add(controller); controller.start();
            }
            CompletableFuture.allOf(specialists.values().stream().map(s->s.ready)
                    .toArray(CompletableFuture[]::new)).get(10,TimeUnit.SECONDS);
            running=true;
        } catch(Exception failure) {
            if(failure instanceof InterruptedException) Thread.currentThread().interrupt();
            close(); throw unavailable();
        }
    }

    public synchronized CompletableFuture<PlanReport> execute(ApprovedPlan plan) {
        if(!running) return CompletableFuture.failedFuture(unavailable());
        Objects.requireNonNull(plan);
        if(sessions.size()>=CAPACITY) return CompletableFuture.failedFuture(new ToolException(
                error(ToolError.Code.CAPACITY_EXCEEDED,ToolError.Outcome.NOT_STARTED)));
        if(plan.steps().size()!=plan.contexts().size()) throw new IllegalArgumentException("One context per step is required");
        var session=new Session(plan);
        sessions.put(session.id,session);
        session.future.whenComplete((report,failure)->{
            sessions.remove(session.id,session);
            synchronized(session) { if(session.work!=null) session.work.cancel(true); }
            kill(session.controller); workers.purge();
        });
        try {
            session.controller=container.acceptNewAgent(namespace+"-plan-"+session.id,new Coordinator(session));
            session.controller.start();
        } catch(Exception failure) { session.future.completeExceptionally(unavailable()); }
        return session.future;
    }

    private final class Session {
        final String id=UUID.randomUUID().toString(), proof=UUID.randomUUID().toString()+UUID.randomUUID();
        final ApprovedPlan plan;
        final Role[] assigned;
        final CompletableFuture<PlanReport> future=new CompletableFuture<>();
        final List<StepResult> results=new ArrayList<>();
        final List<MessageTrace> messages=new ArrayList<>();
        final List<ProgressEvent> events=new ArrayList<>();
        long sequence;
        AID owner, target;
        String correlation;
        int index, bytes;
        boolean claimed, agreed;
        StepResult pending;
        Future<?> work;
        AgentController controller;
        Session(ApprovedPlan plan) {
            this.plan=plan;
            assigned=plan.steps().stream().map(step->Objects.requireNonNull(roles.roleFor(step.tool()))).toArray(Role[]::new);
        }
        boolean expired() { return !Instant.now().isBefore(plan.deadline()); }
        String reference() { return id+":"+index; }
        boolean matches(ACLMessage message) {
            String supplied=message.getUserDefinedParameter(PROOF);
            return !future.isDone() && id.equals(message.getConversationId())
                    && ONTOLOGY.equals(message.getOntology()) && "text/plain".equals(message.getLanguage())
                    && FIPANames.InteractionProtocol.FIPA_REQUEST.equals(message.getProtocol())
                    && reference().equals(message.getContent()) && supplied!=null && supplied.length()==proof.length()
                    && MessageDigest.isEqual(proof.getBytes(StandardCharsets.US_ASCII),supplied.getBytes(StandardCharsets.US_ASCII));
        }
        void trace(ACLMessage message) {
            if(messages.size()>=64) return;
            var receivers=message.getAllReceiver();
            messages.add(new MessageTrace(message.getSender().getName(),
                    receivers.hasNext()?((AID)receivers.next()).getName():owner.getName(),
                    ACLMessage.getPerformative(message.getPerformative()),message.getConversationId(),
                    message.getReplyWith(),message.getInReplyTo(),plan.steps().get(index).tool(),Instant.now()));
        }
        void finish(ToolError failure) {
            if(future.isDone()) return;
            if(failure!=null && index<plan.steps().size()) results.add(new StepResult(index,
                    plan.steps().get(index).tool(),assigned[index],null,failure));
            if(failure!=null) {
                if(index<plan.steps().size()) emit(ProgressActor.valueOf(assigned[index].name()),ProgressStage.FAILED,index,"The step could not be completed.");
                emit(ProgressActor.COORDINATOR,ProgressStage.FAILED,-1,"Plan stopped after a failed step. No later steps were started.");
            } else if(results.stream().anyMatch(this::submitted)) {
                emit(ProgressActor.COORDINATOR,ProgressStage.SUBMITTED,-1,"Remote processing accepted. Its completion must be checked before continuing.");
            } else emit(ProgressActor.COORDINATOR,ProgressStage.COMPLETED,-1,"All planned steps completed.");
            future.complete(new PlanReport(results,messages));
        }
        boolean submitted(StepResult result) {
            return result.error()==null && result.result()!=null
                    && bridge.describe(plan.steps().get(result.index())).execution()==ToolOperation.Execution.OPTIONAL_JOB
                    && result.result().path("accepted").asBoolean(false) && result.result().path("jobId").isTextual()
                    && !result.result().path("jobId").asText().isBlank();
        }
        void emit(ProgressActor actor,ProgressStage stage,int step,String message) {
            if(events.size()==64) events.remove(0);
            var now=Instant.now();
            events.add(new ProgressEvent(++sequence,now,actor,stage,step,step>=0?plan.steps().get(step).tool():null,message));
            var progress=new PlanProgress(now,plan.steps().size(),(int)results.stream().filter(result->result.error()==null).count(),events);
            try { plan.observer().accept(progress); }
            catch(RuntimeException ignored) { /* Feedback must not change the execution outcome. */ }
        }
    }

    private final class Coordinator extends Agent {
        private final Session session;
        Coordinator(Session session) { this.session=session; }
        @Override protected void setup() {
            setQueueSize(32);
            synchronized(session) {
                session.owner=getAID();
                session.emit(ProgressActor.COORDINATOR,ProgressStage.STARTED,-1,"Coordinator started the plan.");
                advance();
            }
            addBehaviour(new CyclicBehaviour(this) {
                public void action() {
                    var message=receive(); if(message==null) { block(); return; }
                    synchronized(session) {
                        if(!session.matches(message) || !Objects.equals(session.target,message.getSender())
                                || !Objects.equals(session.correlation,message.getInReplyTo())) return;
                        if(session.expired()) { timeout(); return; }
                        int performative=message.getPerformative();
                        if(performative==ACLMessage.AGREE && !session.agreed) {
                            session.trace(message); session.agreed=true;
                        } else if(performative==ACLMessage.INFORM && session.agreed && session.pending!=null
                                && session.pending.error()==null) {
                            session.trace(message);
                            var completed=session.pending; session.results.add(completed); session.pending=null;
                            boolean submitted=session.submitted(completed);
                            session.emit(ProgressActor.valueOf(session.assigned[session.index].name()),submitted?ProgressStage.SUBMITTED:ProgressStage.COMPLETED,session.index,
                                    submitted?"The node accepted a processing job; it has not finished yet.":"Finished the assigned step.");
                            session.index++; session.claimed=false; session.agreed=false;
                            if(submitted) session.finish(null);
                            else advance();
                        } else if(performative==ACLMessage.FAILURE || performative==ACLMessage.REFUSE) {
                            session.trace(message);
                            session.finish(session.pending!=null && session.pending.error()!=null?session.pending.error():
                                    error(ToolError.Code.DEPENDENCY_UNAVAILABLE,ToolError.Outcome.UNKNOWN));
                        }
                    }
                }
            });
            addBehaviour(new TickerBehaviour(this,50) {
                protected void onTick() { synchronized(session) { if(!session.future.isDone() && session.expired()) timeout(); } }
            });
        }
        private void timeout() { session.finish(error(ToolError.Code.TIMEOUT,
                session.claimed?ToolError.Outcome.UNKNOWN:ToolError.Outcome.NOT_STARTED)); }
        private void advance() {
            if(session.future.isDone()) return;
            if(session.index==session.plan.steps().size()) { session.finish(null); return; }
            if(session.expired()) { timeout(); return; }
            try {
                Role role=session.assigned[session.index];
                var expected=specialists.get(role).getAID();
                var template=description(role,expected);
                if(Arrays.stream(DFService.search(this,template)).noneMatch(d->expected.equals(d.getName())))
                    throw new IllegalStateException("Specialist unavailable");
                if(session.expired()) { timeout(); return; }
                session.target=expected; session.correlation=UUID.randomUUID().toString();
                var request=new ACLMessage(ACLMessage.REQUEST); request.setSender(getAID()); request.addReceiver(expected);
                request.setConversationId(session.id); request.setReplyWith(session.correlation);
                request.setProtocol(FIPANames.InteractionProtocol.FIPA_REQUEST); request.setOntology(ONTOLOGY);
                request.setLanguage("text/plain"); request.setContent(session.reference());
                request.setReplyByDate(Date.from(session.plan.deadline())); request.addUserDefinedParameter(PROOF,session.proof);
                session.trace(request);
                session.emit(ProgressActor.COORDINATOR,ProgressStage.ASSIGNED,session.index,
                        "Assigned the step to the "+role.name().toLowerCase(java.util.Locale.ROOT).replace('_',' ')+" specialist.");
                send(request);
            } catch(Exception failure) { session.finish(error(ToolError.Code.DEPENDENCY_UNAVAILABLE,ToolError.Outcome.NOT_STARTED)); }
        }
        @Override protected void takeDown() {
            synchronized(session) {
                if(!session.future.isDone()) session.finish(error(ToolError.Code.DEPENDENCY_UNAVAILABLE,
                        session.claimed?ToolError.Outcome.UNKNOWN:ToolError.Outcome.NOT_STARTED));
            }
        }
    }

    private final class Specialist extends Agent {
        final Role role;
        final CompletableFuture<Void> ready=new CompletableFuture<>(), stopped=new CompletableFuture<>();
        Specialist(Role role) { this.role=role; }
        @Override protected void setup() {
            try {
                setQueueSize(32); setEnabledO2ACommunication(true,CAPACITY);
                DFService.register(this,description(role,getAID()));
                var pump=new CyclicBehaviour(this) {
                    public void action() {
                        Object completion=getO2AObject();
                        if(completion instanceof Completion done) {
                            synchronized(done.session) {
                                if(!done.session.future.isDone() && done.index==done.session.index)
                                    reply(done.request,done.session,done.session.pending.error()==null?ACLMessage.INFORM:ACLMessage.FAILURE);
                            }
                            return;
                        }
                        var request=receive(); if(request==null) { block(); return; }
                        if(request.getConversationId()==null) return;
                        var session=sessions.get(request.getConversationId()); if(session==null) return;
                        synchronized(session) {
                            if(request.getPerformative()!=ACLMessage.REQUEST || !session.matches(request)
                                    || !Objects.equals(session.owner,request.getSender())
                                    || !Objects.equals(session.target,getAID()) || session.assigned[session.index]!=role
                                    || !Objects.equals(session.correlation,request.getReplyWith()) || session.claimed) return;
                            session.claimed=true;
                            if(session.expired()) {
                                session.pending=failure(session,ToolError.Code.TIMEOUT,ToolError.Outcome.NOT_STARTED);
                                reply(request,session,ACLMessage.REFUSE); return;
                            }
                            reply(request,session,ACLMessage.AGREE);
                            session.emit(ProgressActor.valueOf(role.name()),ProgressStage.ACCEPTED,session.index,"Accepted the assigned step; waiting for a worker.");
                            int index=session.index;
                            try { session.work=workers.submit(()->invoke(session,index,request)); }
                            catch(RejectedExecutionException full) {
                                session.pending=failure(session,ToolError.Code.CAPACITY_EXCEEDED,ToolError.Outcome.NOT_STARTED);
                                reply(request,session,ACLMessage.FAILURE);
                            }
                        }
                    }
                };
                addBehaviour(pump); setO2AManager(pump); ready.complete(null);
            } catch(Exception failure) { ready.completeExceptionally(unavailable()); doDelete(); }
        }
        private void invoke(Session session,int index,ACLMessage request) {
            StepResult outcome;
            synchronized(session) {
                if(session.future.isDone()) return;
                if(session.expired()) { complete(session,index,request,failure(session,ToolError.Code.TIMEOUT,ToolError.Outcome.NOT_STARTED)); return; }
                session.emit(ProgressActor.valueOf(role.name()),ProgressStage.STARTED,index,
                        mcp==null?"Working on the assigned step.":"Discovering the MCP tool and executing the assigned step.");
            }
            var step=session.plan.steps().get(index);
            boolean mutation=false;
            try {
                var effect=bridge.describe(step).effect();
                mutation=effect==ToolOperation.Effect.WRITE || effect==ToolOperation.Effect.START_PROCESSING;
                if(session.future.isDone() || Thread.currentThread().isInterrupted()) return;
                if(session.expired()) { complete(session,index,request,failure(session,ToolError.Code.TIMEOUT,ToolError.Outcome.NOT_STARTED)); return; }
                JsonNode result=mcp==null?bridge.invoke(role,session.plan.contexts().get(index),session.plan.scope(),step)
                        :mcp.invoke(role,session.plan.contexts().get(index),session.plan.scope(),step);
                var size=new OutputStream() {
                    int count;
                    public void write(int value) throws IOException { if(++count>MAX_BYTES-session.bytes) throw new IOException("Result limit"); }
                    @Override public void write(byte[] value,int offset,int length) throws IOException {
                        if(length>MAX_BYTES-session.bytes-count) throw new IOException("Result limit"); count+=length;
                    }
                };
                try { json.writeValue(size,result); }
                catch(IOException tooLarge) { complete(session,index,request,failure(session,ToolError.Code.RESULT_UNAVAILABLE,ToolError.Outcome.COMPLETED)); return; }
                synchronized(session) { session.bytes+=size.count; }
                outcome=new StepResult(index,step.tool(),role,result==null?null:result.deepCopy(),null);
            } catch(Exception failure) {
                if(failure instanceof InterruptedException) Thread.currentThread().interrupt();
                var classified=ToolErrors.classify(failure,mutation).error();
                outcome=new StepResult(index,step.tool(),role,null,new ToolError(classified.code(),
                        "The specialist tool call failed",classified.retry(),classified.outcome(),classified.diagnosticId()));
            }
            complete(session,index,request,outcome);
        }
        private void complete(Session session,int index,ACLMessage request,StepResult outcome) {
            synchronized(session) {
                if(session.future.isDone() || session.index!=index) return;
                session.pending=outcome;
                try { putO2AObject(new Completion(session,index,request),false); }
                catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            }
        }
        private void reply(ACLMessage request,Session session,int performative) {
            var response=request.createReply(); response.setSender(getAID()); response.setPerformative(performative);
            response.setContent(session.reference()); response.addUserDefinedParameter(PROOF,session.proof); send(response);
        }
        @Override protected void takeDown() {
            try { DFService.deregister(this); } catch(Exception ignored) { }
            finally { stopped.complete(null); }
        }
    }

    private record Completion(Session session,int index,ACLMessage request) { }
    private DFAgentDescription description(Role role,AID aid) {
        var description=new DFAgentDescription(); description.setName(aid);
        var service=new ServiceDescription(); service.setType(ONTOLOGY+"-"+role.name());
        service.setName(namespace+"-"+role.name()); description.addServices(service); return description;
    }
    private static StepResult failure(Session session,ToolError.Code code,ToolError.Outcome outcome) {
        return new StepResult(session.index,session.plan.steps().get(session.index).tool(),session.assigned[session.index],null,error(code,outcome));
    }
    private static ToolError error(ToolError.Code code,ToolError.Outcome outcome) {
        return new ToolError(code,"The specialist plan could not complete",ToolError.Retry.NEVER,outcome,UUID.randomUUID().toString());
    }
    private static ToolException unavailable() {
        return new ToolException(error(ToolError.Code.DEPENDENCY_UNAVAILABLE,ToolError.Outcome.NOT_STARTED));
    }
    private static void kill(AgentController controller) { if(controller!=null) try { controller.kill(); } catch(Exception ignored) { } }
    @Override public synchronized void close() {
        running=false; closed=true;
        new ArrayList<>(sessions.values()).forEach(session->session.future.cancel(true));
        permanent.forEach(SpecialistPlatform::kill);
        try { CompletableFuture.allOf(specialists.values().stream().filter(s->s.ready.isDone() && !s.ready.isCompletedExceptionally())
                .map(s->s.stopped).toArray(CompletableFuture[]::new)).get(5,TimeUnit.SECONDS); }
        catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        catch(Exception ignored) { }
        permanent.clear();
    }
}
