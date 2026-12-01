package org.taniwha.agents;

import com.fasterxml.jackson.databind.ObjectMapper;
import jade.core.AID;
import jade.core.Agent;
import jade.core.behaviours.CyclicBehaviour;
import jade.domain.DFService;
import jade.domain.FIPAAgentManagement.DFAgentDescription;
import jade.domain.FIPAAgentManagement.ServiceDescription;
import jade.lang.acl.ACLMessage;
import jade.lang.acl.MessageTemplate;
import org.taniwha.tools.*;

import java.util.ArrayList;
import java.util.Objects;
import static org.taniwha.agents.AgentContracts.*;

/** Observation-driven planning with a fixed maximum of two aggregate computations, never invented cohort criteria. */
final class DatasetSummaryAgent extends Agent {
    private final InspectionSession<DatasetSummaryContracts.Report> session;
    private final String gatewayName;
    private final ObjectMapper json;
    private final DatasetSummaryPolicy policy;
    private final ArrayList<DatasetSummaryContracts.Decision> decisions=new ArrayList<>();
    private AID gateway;
    private Command current;
    private String replyToken;

    DatasetSummaryAgent(InspectionSession<DatasetSummaryContracts.Report> session,String gatewayName,
                        ObjectMapper json,DatasetSummaryPolicy policy) {
        this.session=session; this.gatewayName=gatewayName; this.json=json; this.policy=policy;
    }

    @Override protected void setup() {
        try {
            setQueueSize(16);
            var query=new DFAgentDescription(); var type=new ServiceDescription();
            type.setType(AgentProtocol.SERVICE); query.addServices(type);
            for(var found:DFService.search(this,query))
                if(gatewayName.equals(found.getName().getLocalName())) gateway=found.getName();
            if(gateway==null) throw new IllegalStateException("Tool gateway not available");
            addBehaviour(new CyclicBehaviour(this) {
                @Override public void action() {
                    if(!session.active()) { doDelete(); return; }
                    var message=receive(MessageTemplate.MatchConversationId(session.id));
                    if(message==null) { block(); return; }
                    if(!AgentProtocol.matches(message) || !gateway.equals(message.getSender())
                            || !Objects.equals(replyToken,message.getInReplyTo())
                            || !session.proof.equals(message.getUserDefinedParameter(AgentProtocol.PROOF))) return;
                    int kind=message.getPerformative();
                    if(kind!=ACLMessage.AGREE && kind!=ACLMessage.INFORM && kind!=ACLMessage.FAILURE && kind!=ACLMessage.REFUSE) return;
                    session.trace(message,current.toolName());
                    if(kind==ACLMessage.AGREE) return;
                    try {
                        if(message.getContent()==null || message.getContent().length()>AgentProtocol.MAX_CONTENT)
                            throw new IllegalArgumentException("Invalid summary reply");
                        var reply=json.readerFor(ToolReply.class)
                                .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                                .<ToolReply>readValue(message.getContent());
                        if(reply.error()!=null) throw new ToolException(reply.error());
                        if(kind!=ACLMessage.INFORM || reply.data()==null || reply.data().isNull())
                            throw new IllegalArgumentException("Missing summary aggregate");
                        if(current instanceof SummaryProfile) {
                            policy.validate(session.summary,reply.data());
                            if(!session.summary.filters().isEmpty()) {
                                sendCommand(new SummaryFilter(policy.filterRequest(session.summary,reply.data())),
                                        "Released feature types support the explicitly requested filters; compute that cohort once.");
                                return;
                            }
                            decisions.add(new DatasetSummaryContracts.Decision("summary.complete",
                                    "No cohort criteria were requested; reuse the released profile without a second computation."));
                        }
                        session.result.complete(policy.report(session.summary,reply.data(),decisions,session.messages()));
                        doDelete();
                    } catch(Exception failure) {
                        session.result.completeExceptionally(ToolErrors.classify(failure,false)); doDelete();
                    }
                }
            });
            sendCommand(new SummaryProfile(policy.profileRequest(session.summary)),
                    "Inspect released variable types and statistics before deciding whether filtering is valid or necessary.");
        } catch(Exception failure) {
            session.result.completeExceptionally(ToolErrors.classify(failure,false)); doDelete();
        }
    }

    private void sendCommand(Command command,String reason) throws java.io.IOException {
        current=command;
        decisions.add(new DatasetSummaryContracts.Decision(command.toolName(),reason));
        var message=AgentProtocol.request(gateway,session,command,json);
        replyToken=message.getReplyWith(); send(message); session.trace(message,command.toolName());
    }
}
