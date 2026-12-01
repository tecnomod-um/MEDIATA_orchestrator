package org.taniwha.agents;

import com.fasterxml.jackson.databind.ObjectMapper;
import jade.core.AID;
import jade.lang.acl.ACLMessage;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.taniwha.agents.AgentContracts.*;
import org.taniwha.tools.ToolCallContext;
import org.taniwha.tools.dto.NodeToolContracts.*;
import java.time.Instant;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

class InspectionSessionTest {
    private final ObjectMapper json=new ObjectMapper();
    private InspectionSession session() { return new InspectionSession(new InspectionRequest("p1",1),
            ToolCallContext.readOnly(UsernamePasswordAuthenticationToken.unauthenticated("alice",null)),Instant.now().plusSeconds(30)); }

    @Test void requestProofConversationAndSenderMustAllMatch() {
        var session=session();
        var message=new ACLMessage(ACLMessage.REQUEST); message.setConversationId(session.id);
        message.setSender(new AID(session.agentName+"@local",AID.ISGUID)); message.addUserDefinedParameter(AgentProtocol.PROOF,session.proof);
        assertThat(session.accepts(message)).isTrue();
        message.addUserDefinedParameter(AgentProtocol.PROOF,"wrong"); assertThat(session.accepts(message)).isFalse();
        message.addUserDefinedParameter(AgentProtocol.PROOF,session.proof); message.setSender(new AID("other@local",AID.ISGUID));
        assertThat(session.accepts(message)).isFalse();
        message.setSender(new AID(session.agentName+"@local",AID.ISGUID)); message.setConversationId("other");
        assertThat(session.accepts(message)).isFalse();
    }

    @Test void nodeScopeAndDuplicateStepTokensAreEnforced() {
        var session=session();
        session.discovered(json.valueToTree(List.of(new org.taniwha.tools.dto.DiscoveryToolContracts.NodeRegistration("n1","Node",""))));
        assertThat(session.claim("one",new Metadata(new Node("n1","p1")))).isTrue();
        assertThat(session.claim("one",new Metadata(new Node("n1","p1")))).isFalse();
        assertThat(session.claim("two",new Metadata(new Node("n1",null)))).isFalse();
        assertThat(session.claim("three",new Metadata(new Node("n2","p1")))).isFalse();
        assertThat(session.claim("four",new Fdp(new FdpQuery(new Node("n1","p1"),FdpResource.CATALOGS,null)))).isFalse();
    }

    @Test void unknownAndWriteCommandsCannotBeDecoded() {
        for(String tool:List.of("schema.remove","node_files.delete","harmonization.start","unknown.tool"))
            assertThatThrownBy(()->AgentProtocol.read(json,"{\"tool\":\""+tool+"\"}")).isInstanceOf(com.fasterxml.jackson.core.JsonProcessingException.class);
        assertThatThrownBy(()->AgentProtocol.read(json,"{\"tool\":\"system.capabilities\",\"authentication\":\"admin\"}"))
                .isInstanceOf(com.fasterxml.jackson.core.JsonProcessingException.class);
    }
}
