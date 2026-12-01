package org.taniwha.service;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.taniwha.model.NodeInfo;

import java.util.*;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class SecurePoolParticipantServiceTest {
    private final NodeService nodes = mock(NodeService.class);
    private final SecurePoolParticipantService service = new SecurePoolParticipantService(nodes);

    @Test void authoritativeRosterIsSortedAndImmutable() {
        node("a", "registered-a", true); node("b", "registered-b", true);
        var result = service.participants(List.of("b", "a"));
        assertThat(result).extracting("nodeId").containsExactly("a", "b");
        assertThat(result).extracting("publicKey").containsExactly("registered-a", "registered-b");
        assertThatThrownBy(result::clear).isInstanceOf(UnsupportedOperationException.class);
        verify(nodes).findNodeById("a"); verify(nodes).findNodeById("b");
        verifyNoMoreInteractions(nodes);
    }

    @Test void invalidParticipantCountsDuplicatesAndNullsFailBeforeLookup() {
        var invalid = new ArrayList<List<String>>();
        invalid.add(null); invalid.add(List.of()); invalid.add(List.of("a"));
        invalid.add(List.of("a", "a")); invalid.add(Arrays.asList("a", null));
        invalid.add(IntStream.range(0, 17).mapToObj(i -> "n" + i).toList());
        for (var ids : invalid) assertStatus(() -> service.participants(ids), HttpStatus.BAD_REQUEST);
        verifyNoInteractions(nodes);
    }

    @Test void missingInactiveKeylessOrDuplicateIdentityFailsClosed() {
        node("a", "registered-a", true);
        assertStatus(() -> service.participants(List.of("a", "b")), HttpStatus.CONFLICT);
        node("b", "registered-b", false);
        assertStatus(() -> service.participants(List.of("a", "b")), HttpStatus.CONFLICT);
        node("b", "registered-b", null);
        assertStatus(() -> service.participants(List.of("a", "b")), HttpStatus.CONFLICT);
        node("b", null, true);
        assertStatus(() -> service.participants(List.of("a", "b")), HttpStatus.CONFLICT);
        node("b", "  ", true);
        assertStatus(() -> service.participants(List.of("a", "b")), HttpStatus.CONFLICT);
        node("b", "registered-a", true);
        assertStatus(() -> service.participants(List.of("a", "b")), HttpStatus.CONFLICT);
    }

    private void node(String id, String key, Boolean active) {
        var node = new NodeInfo(id, "https://" + id, "Site", null, null, null, key);
        node.setActive(active);
        when(nodes.findNodeById(id)).thenReturn(node);
    }
    private static void assertStatus(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, HttpStatus status) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ResponseStatusException.class,
                failure -> assertThat(failure.getStatusCode()).isEqualTo(status));
    }
}
