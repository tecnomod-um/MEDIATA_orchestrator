package org.taniwha.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.taniwha.dto.CleaningBatchDTO;
import org.taniwha.model.*;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CleaningBatchServiceTest {
    private final CleaningBatchJournal journal=mock(CleaningBatchJournal.class);
    private final NodeAccessService access=mock(NodeAccessService.class);
    private final NodeService nodes=mock(NodeService.class);
    private final CleaningParticipantClient client=mock(CleaningParticipantClient.class);
    private final ObjectMapper json=new ObjectMapper();
    private final CleaningBatchService service=new CleaningBatchService(journal,access,nodes,client,json);
    private final List<String> events=new ArrayList<>();
    private String durableDecision;

    @BeforeEach void setup() throws Exception {
        doAnswer(call -> { CleaningBatch batch=call.getArgument(0); durableDecision=batch.getState(); events.add("save:"+durableDecision); return null; }).when(journal).saveOwned(any());
        when(client.phase(any(),any(),anyString())).thenAnswer(call -> {
            CleaningBatch.Participant participant=call.getArgument(1); String phase=call.getArgument(2);
            events.add(phase+":"+participant.nodeId());
            if(phase.equals("commit")) assertThat(durableDecision).isEqualTo("COMMIT_DECIDED");
            if(phase.equals("abort")) assertThat(durableDecision).isEqualTo("ABORT_DECIDED");
            return switch(phase) { case "prepare" -> "PREPARED"; case "apply" -> "APPLIED"; case "commit" -> "COMMITTED"; default -> "ABORTED"; };
        });
    }
    @AfterEach void close() { service.shutdown(); }
    private CleaningBatch batch() {
        var batch=new CleaningBatch(); batch.setId(UUID.randomUUID().toString()); batch.setOwner("alice");
        batch.setState("PREPARING"); batch.setLeaseOwner("worker"); batch.setLeaseUntil(Instant.now().plusSeconds(720));
        batch.setParticipants(List.of(new CleaningBatch.Participant("a","https://a","NEW",List.of()),new CleaningBatch.Participant("b","https://b","NEW",List.of())));
        return batch;
    }

    @Test void allParticipantsPrepareAndApplyBeforeTheDurableCommitDecision() {
        CleaningBatch batch=batch(); service.advance(batch);
        assertThat(batch.getState()).isEqualTo("COMMITTED");
        assertThat(events.stream().filter(event -> !event.startsWith("save:"))).containsExactly("prepare:a","prepare:b","apply:a","apply:b","commit:a","commit:b");
        assertThat(events.indexOf("save:COMMIT_DECIDED")).isLessThan(events.indexOf("commit:a"));
    }
    @Test void failedApplyDurablyAbortsEveryParticipantIncludingTheFailingOne() throws Exception {
        doThrow(new IllegalStateException("lost reply")).when(client).phase(any(),argThat(participant -> participant.nodeId().equals("b")),eq("apply"));
        CleaningBatch batch=batch(); service.advance(batch);
        assertThat(batch.getState()).isEqualTo("ROLLED_BACK");
        assertThat(events).contains("abort:a","abort:b");
        verify(client,never()).phase(any(),any(),eq("commit"));
    }
    @Test void anUnreachableRollbackIsNotReportedAsRolledBack() throws Exception {
        doThrow(new IllegalStateException()).when(client).phase(any(),any(),eq("prepare"));
        doThrow(new IllegalStateException()).when(client).phase(any(),argThat(participant -> participant.nodeId().equals("b")),eq("abort"));
        CleaningBatch batch=batch(); service.advance(batch);
        assertThat(batch.getState()).isEqualTo("ABORT_DECIDED");
        assertThat(batch.getLeaseUntil()).isAfter(Instant.now());
        assertThat(batch.getParticipants().get(0).state()).isEqualTo("ABORTED");
        doReturn("ABORTED").when(client).phase(any(),any(),eq("abort"));
        service.advance(batch);
        assertThat(batch.getState()).isEqualTo("ROLLED_BACK");
    }
    @Test void lostCommitReplyRetriesOnlyTheChosenCommitNeverRollback() throws Exception {
        doThrow(new IllegalStateException()).doReturn("COMMITTED").when(client).phase(any(),argThat(participant -> participant.nodeId().equals("b")),eq("commit"));
        CleaningBatch batch=batch(); service.advance(batch);
        assertThat(batch.getState()).isEqualTo("COMMIT_DECIDED");
        service.advance(batch);
        assertThat(batch.getState()).isEqualTo("COMMITTED");
        verify(client,never()).phase(any(),any(),eq("abort"));
        verify(client,times(1)).phase(any(),argThat(participant -> participant.nodeId().equals("a")),eq("commit"));
    }
    @Test void journalOrLeaseFailureCannotPublishOrPretendRollback() throws Exception {
        doThrow(new IllegalStateException("lease lost")).when(journal).saveOwned(any());
        service.advance(batch());
        verifyNoInteractions(client);
    }
    @Test void submissionIsBoundToCallerAccessAndIdempotentRequestContent() throws Exception {
        var caller=new UsernamePasswordAuthenticationToken("alice","unused",List.of());
        var request=new CleaningBatchDTO.Start(UUID.randomUUID().toString(),List.of(new CleaningBatchDTO.File("a","a.csv","a".repeat(64),json.createObjectNode().put("trimWhitespace",true))));
        when(access.checkUserAccess("a","token")).thenReturn(true);
        NodeInfo node=mock(NodeInfo.class); when(node.getNodeId()).thenReturn("a"); when(node.getServiceUrl()).thenReturn("https://a"); when(nodes.findNodeById("a")).thenReturn(node);
        service.start(caller,"token",request);
        var captor=org.mockito.ArgumentCaptor.forClass(CleaningBatch.class); verify(journal).insert(captor.capture());
        var saved=captor.getValue(); when(journal.find(request.requestId())).thenReturn(saved);
        assertThat(service.start(caller,"token",request).transactionId()).isEqualTo(saved.getId());
        assertThatThrownBy(() -> service.start(new UsernamePasswordAuthenticationToken("bob","unused",List.of()),"token",request))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        when(access.checkUserAccess("a","token")).thenReturn(false);
        assertThatThrownBy(() -> service.start(caller,"token",request)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }
}
