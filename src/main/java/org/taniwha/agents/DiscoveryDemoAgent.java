package org.taniwha.agents;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jade.core.AID;
import jade.core.Agent;
import jade.core.behaviours.CyclicBehaviour;
import jade.domain.DFService;
import jade.domain.FIPAAgentManagement.DFAgentDescription;
import jade.domain.FIPAAgentManagement.ServiceDescription;
import jade.lang.acl.ACLMessage;
import jade.lang.acl.MessageTemplate;
import org.taniwha.agents.AgentContracts.*;
import org.taniwha.dto.SystemCapabilitiesDTO;
import org.taniwha.tools.*;
import org.taniwha.tools.dto.DiscoveryToolContracts.*;
import org.taniwha.tools.dto.NodeToolContracts.*;
import java.util.*;

/** Deliberately deterministic: inspect discovery state, then read metadata from at most three nodes. */
final class DiscoveryDemoAgent extends Agent {
    private final InspectionSession<InspectionReport> session;
    private final String gatewayName;
    private final ObjectMapper json;
    private final Deque<Command> plan=new ArrayDeque<>();
    private final List<StepFailure> failures=new ArrayList<>();
    private final Map<String,Check> checks=new LinkedHashMap<>();
    private List<ProjectSummary> projects=List.of();
    private SystemCapabilitiesDTO capabilities;
    private AID gateway;
    private Command current;
    private String replyToken;

    DiscoveryDemoAgent(InspectionSession<InspectionReport> session,String gatewayName,ObjectMapper json) {
        this.session=session; this.gatewayName=gatewayName; this.json=json;
    }

    @Override protected void setup() {
        try {
            setQueueSize(32);
            var query=new DFAgentDescription(); var type=new ServiceDescription(); type.setType(AgentProtocol.SERVICE); query.addServices(type);
            for(var match:DFService.search(this,query)) if(gatewayName.equals(match.getName().getLocalName())) gateway=match.getName();
            if(gateway==null) throw new IllegalStateException("Tool gateway not registered");
            plan.add(new Capabilities()); plan.add(new Projects()); plan.add(new ListNodes(new NodeQuery(session.request.projectId())));
            addBehaviour(new CyclicBehaviour(this) {
                public void action() {
                    if(!session.active()) { doDelete(); return; }
                    var message=receive(MessageTemplate.MatchConversationId(session.id));
                    if(message==null) { block(); return; }
                    if(!AgentProtocol.matches(message) || !gateway.equals(message.getSender())
                            || !Objects.equals(replyToken,message.getInReplyTo())
                            || !session.proof.equals(message.getUserDefinedParameter(AgentProtocol.PROOF))) return;
                    int performative=message.getPerformative();
                    if(performative!=ACLMessage.AGREE && performative!=ACLMessage.INFORM
                            && performative!=ACLMessage.REFUSE && performative!=ACLMessage.FAILURE) return;
                    session.trace(message,current.toolName());
                    if(performative==ACLMessage.AGREE) return;
                    try {
                        if(message.getContent()==null || message.getContent().length()>AgentProtocol.MAX_CONTENT) throw new IllegalArgumentException("Invalid tool reply");
                        ToolReply result=json.readerFor(ToolReply.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(message.getContent());
                        if(result.error()!=null) failures.add(new StepFailure(current.toolName(),nodeId(current),result.error()));
                        else if(performative!=ACLMessage.INFORM || result.data()==null || result.data().isNull()) throw new IllegalArgumentException("Missing result");
                        else consume(result.data());
                    } catch(Exception invalid) {
                        failures.add(new StepFailure(current.toolName(),nodeId(current),new ToolException(ToolError.Code.INVALID_DEPENDENCY_RESPONSE,
                                "The agent received an invalid tool result",ToolError.Retry.NEVER,ToolError.Outcome.COMPLETED).error()));
                    }
                    next();
                }
            });
            next();
        } catch(Exception failed) { session.fail(ToolError.Code.DEPENDENCY_UNAVAILABLE,"The discovery agent could not start"); doDelete(); }
    }

    private void consume(com.fasterxml.jackson.databind.JsonNode data) {
        if(current instanceof Capabilities) {
            if(!data.path("semanticIntegration").isBoolean() || !data.path("hl7fhir").isBoolean()) throw new IllegalArgumentException("Invalid capabilities");
            capabilities=new SystemCapabilitiesDTO(data.path("semanticIntegration").asBoolean(),data.path("hl7fhir").asBoolean());
        } else if(current instanceof Projects) {
            projects=json.convertValue(data,json.getTypeFactory().constructCollectionType(List.class,ProjectSummary.class));
        } else if(current instanceof ListNodes) {
            List<NodeRegistration> nodes=json.convertValue(data,json.getTypeFactory().constructCollectionType(List.class,NodeRegistration.class));
            for(var node:nodes.stream().limit(session.request.maxNodes()).toList()) {
                checks.put(node.nodeId(),new Check(node.nodeId(),node.name()));
                var reference=new Node(node.nodeId(),session.request.projectId());
                plan.add(new Metadata(reference)); plan.add(new Fdp(new FdpQuery(reference,FdpResource.ROOT,null)));
            }
        } else if(current instanceof Metadata metadata) {
            if(!data.isObject()) throw new IllegalArgumentException("Invalid metadata");
            checks.get(metadata.node().nodeId()).metadata=true;
        } else if(current instanceof Fdp fdp) {
            if(!data.path("content").isTextual() || data.path("content").asText().isBlank()) throw new IllegalArgumentException("Missing FDP metadata");
            checks.get(fdp.query().node().nodeId()).fdp=true;
        }
    }

    private void next() {
        if(!session.active()) { doDelete(); return; }
        current=plan.poll();
        if(current==null) {
            var nodes=checks.values().stream().map(c->new NodeCheck(c.id,c.name,c.metadata,c.fdp)).toList();
            session.result.complete(new InspectionReport(session.id,failures.isEmpty()?RunState.COMPLETED:RunState.PARTIAL,
                    capabilities,projects,nodes,failures,session.messages()));
            doDelete(); return;
        }
        try {
            var message=AgentProtocol.request(gateway,session,current,json); replyToken=message.getReplyWith();
            session.trace(message,current.toolName()); send(message);
        } catch(Exception failure) { session.fail(ToolError.Code.INTERNAL_ERROR,"The agent command could not be encoded"); doDelete(); }
    }
    private static String nodeId(Command command) {
        if(command instanceof Metadata metadata) return metadata.node().nodeId();
        if(command instanceof Fdp fdp) return fdp.query().node().nodeId();
        return null;
    }
    private static final class Check {
        final String id,name; boolean metadata,fdp;
        Check(String id,String name) { this.id=id; this.name=name; }
    }
}
