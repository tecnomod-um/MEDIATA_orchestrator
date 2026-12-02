package org.taniwha.agents;

import com.fasterxml.jackson.databind.ObjectMapper;
import jade.core.Agent;
import jade.core.behaviours.CyclicBehaviour;
import jade.domain.DFService;
import jade.domain.FIPAAgentManagement.DFAgentDescription;
import jade.domain.FIPAAgentManagement.ServiceDescription;
import jade.lang.acl.ACLMessage;
import org.taniwha.agents.AgentContracts.*;
import org.taniwha.tools.*;
import java.util.concurrent.*;

/** ACL gateway for a closed set of read-only typed tool calls, not arbitrary method dispatch. */
final class ToolGatewayAgent extends Agent {
    private final ReadToolAdapter tools;
    private final ObjectMapper json;
    private final ConcurrentHashMap<String,InspectionSession<?>> sessions;
    private final ThreadPoolExecutor workers;
    private final CompletableFuture<Void> ready;

    ToolGatewayAgent(ReadToolAdapter tools,ObjectMapper json,ConcurrentHashMap<String,InspectionSession<?>> sessions,
                     ThreadPoolExecutor workers,CompletableFuture<Void> ready) {
        this.tools=tools; this.json=json; this.sessions=sessions; this.workers=workers; this.ready=ready;
    }

    @Override protected void setup() {
        try {
            setQueueSize(64); setEnabledO2ACommunication(true,16);
            var description=new DFAgentDescription(); description.setName(getAID());
            var service=new ServiceDescription(); service.setType(AgentProtocol.SERVICE); service.setName(getLocalName());
            description.addServices(service); DFService.register(this,description);
            var pump=new CyclicBehaviour(this) {
                public void action() {
                    Object completed=getO2AObject();
                    if(completed instanceof Completion response) {
                        if(response.session().active()) reply(response.request(),response.performative(),response.session(),response.content());
                        return;
                    }
                    ACLMessage request=receive();
                    if(request==null) { block(); return; }
                    if(request.getPerformative()!=ACLMessage.REQUEST || !AgentProtocol.matches(request)) return;
                    if(request.getConversationId()==null || request.getConversationId().length()>100) return;
                    var session=sessions.get(request.getConversationId());
                    if(session==null || !session.accepts(request)) return;
                    Command command;
                    try {
                        command=AgentProtocol.read(json,request.getContent());
                        if(!session.claim(request.getReplyWith(),command)) throw new IllegalArgumentException("Request is outside this inspection");
                    } catch(Exception invalid) {
                        failure(request,ACLMessage.REFUSE,session,new ToolException(ToolError.Code.INVALID_INPUT,
                                "The demo accepts only its bounded read-only inspection commands",ToolError.Retry.NEVER,ToolError.Outcome.NOT_STARTED).error());
                        return;
                    }
                    session.result.event(org.taniwha.agents.platform.PlatformContracts.ProgressStage.ACCEPTED,command.toolName(),"Tool gateway accepted the operation; waiting for a worker.");
                    reply(request,ACLMessage.AGREE,session,null);
                    try {
                        Future<?> work=workers.submit(()->execute(request,session,command));
                        session.work=work;
                        if(!session.active()) work.cancel(true);
                    } catch(RejectedExecutionException full) {
                        failure(request,ACLMessage.FAILURE,session,new ToolException(ToolError.Code.CAPACITY_EXCEEDED,
                                "The agent tool executor is busy",ToolError.Retry.SAFE_TO_RETRY,ToolError.Outcome.NOT_STARTED).error());
                    }
                }
            };
            addBehaviour(pump); setO2AManager(pump); ready.complete(null);
        } catch(Exception failure) { ready.completeExceptionally(failure); doDelete(); }
    }

    private void execute(ACLMessage request,InspectionSession<?> session,Command command) {
        if(!session.active()) return;
        session.result.event(org.taniwha.agents.platform.PlatformContracts.ProgressStage.STARTED,command.toolName(),"Discovery agent is executing the operation.");
        int performative=ACLMessage.INFORM;
        String content;
        try {
            var data=tools.execute(session.executionContext(command),command);
            if(command instanceof ListNodes) session.discovered(data);
            if(command instanceof SummaryProfile) session.baseline(data);
            content=json.writeValueAsString(new ToolReply(data,null));
            if(content.length()>AgentProtocol.MAX_CONTENT) throw new ToolException(ToolError.Code.CAPACITY_EXCEEDED,
                    "Tool output exceeds the demo message limit",ToolError.Retry.NEVER,ToolError.Outcome.COMPLETED);
        } catch(Exception failure) {
            performative=ACLMessage.FAILURE;
            try { content=json.writeValueAsString(new ToolReply(null,ToolErrors.classify(failure,false).error())); }
            catch(Exception serialization) { session.fail(ToolError.Code.INTERNAL_ERROR,"The tool reply could not be encoded"); return; }
        }
        if(session.active()) try { putO2AObject(new Completion(request,session,performative,content),false); }
        catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }

    private void failure(ACLMessage request,int performative,InspectionSession<?> session,ToolError error) {
        try { reply(request,performative,session,json.writeValueAsString(new ToolReply(null,error))); }
        catch(Exception failure) { session.fail(ToolError.Code.INTERNAL_ERROR,"The tool reply could not be encoded"); }
    }
    private void reply(ACLMessage request,int performative,InspectionSession<?> session,String content) {
        var response=request.createReply(); response.setPerformative(performative);
        response.addUserDefinedParameter(AgentProtocol.PROOF,session.proof);
        if(content!=null) response.setContent(content);
        send(response);
    }
    @Override protected void takeDown() { try { DFService.deregister(this); } catch(Exception ignored) { } }
    private record Completion(ACLMessage request,InspectionSession<?> session,int performative,String content) { }
}
