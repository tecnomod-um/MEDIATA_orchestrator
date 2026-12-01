package org.taniwha.agents;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jade.core.AID;
import jade.domain.FIPANames;
import jade.lang.acl.ACLMessage;
import org.taniwha.agents.AgentContracts.Command;
import java.util.Date;
import java.util.UUID;

final class AgentProtocol {
    static final String ONTOLOGY="mediata-read-tools-v1";
    static final String LANGUAGE="application/json";
    static final String SERVICE="mediata-read-tools";
    static final String PROOF="mediata-task-proof";
    static final int MAX_CONTENT=1_000_000;
    private AgentProtocol() { }

    static boolean matches(ACLMessage message) {
        return ONTOLOGY.equals(message.getOntology()) && LANGUAGE.equals(message.getLanguage())
                && FIPANames.InteractionProtocol.FIPA_REQUEST.equals(message.getProtocol());
    }
    static Command read(ObjectMapper mapper,String content) throws java.io.IOException {
        if(content==null || content.length()>64000) throw new IllegalArgumentException("Invalid command size");
        return mapper.readerFor(Command.class).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(content);
    }
    static ACLMessage request(AID recipient,InspectionSession<?> session,Command command,ObjectMapper mapper) throws java.io.IOException {
        var message=new ACLMessage(ACLMessage.REQUEST);
        message.addReceiver(recipient); message.setConversationId(session.id); message.setReplyWith(UUID.randomUUID().toString());
        message.setProtocol(FIPANames.InteractionProtocol.FIPA_REQUEST); message.setOntology(ONTOLOGY); message.setLanguage(LANGUAGE);
        message.setReplyByDate(Date.from(session.deadline)); message.addUserDefinedParameter(PROOF,session.proof);
        message.setContent(mapper.writeValueAsString(command));
        return message;
    }
}
