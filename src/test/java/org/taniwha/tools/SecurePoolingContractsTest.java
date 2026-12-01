package org.taniwha.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.taniwha.tools.dto.NodeScope;
import org.taniwha.tools.dto.NodeToolContracts.Node;
import org.taniwha.tools.dto.SecurePoolingContracts.*;

import java.util.*;

import static org.assertj.core.api.Assertions.*;

class SecurePoolingContractsTest {
    private final ObjectMapper json = new ObjectMapper();
    private final Node a = new Node("a", "project-a");
    private final Node b = new Node("b", "project-b");

    @Test void typedScopeAndCollectionsAreImmutableSnapshots() {
        var source = new Source(a, "a.csv", null);
        var members = new ArrayList<>(List.of(new Member("a", "a.csv", "age"), new Member("b", "b.csv", "age")));
        var feature = new Feature("age", FeatureType.continuous, members);
        var sources = new ArrayList<>(List.of(new Source(b, "b.csv", null), source));
        var features = new ArrayList<>(List.of(feature));
        var request = new Request(sources, features);
        members.clear(); sources.clear(); features.clear();
        NodeScope scope = request;
        assertThat(scope.scopedNodes()).containsExactly(a, b);
        assertThat(request.sources()).hasSize(2);
        assertThat(request.features()).containsExactly(feature);
        assertThat(feature.members()).hasSize(2);
        assertThatThrownBy(() -> request.sources().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> request.features().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> feature.members().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> scope.scopedNodes().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test void sourceFilterUsesTypedContractInsteadOfMutableJsonMap() {
        var filter = Arrays.stream(Source.class.getRecordComponents())
                .filter(component -> component.getName().equals("filters")).findFirst().orElseThrow();
        assertThat(filter.getType().getSimpleName()).isEqualTo("FilterDocument");
        assertThat(Map.class.isAssignableFrom(filter.getType())).isFalse();
    }

    @Test void callerCannotSupplyParticipantKeysInRequest() throws Exception {
        var request = validRequest();
        var wire = json.valueToTree(request);
        assertThat(wire.has("participants")).isFalse();
        assertThat(wire.toString()).doesNotContain("publicKey");
        var injected = (com.fasterxml.jackson.databind.node.ObjectNode) wire;
        injected.set("participants", json.readTree("[{\"nodeId\":\"a\",\"publicKey\":\"attacker\"}]"));
        assertThatThrownBy(() -> json.treeToValue(injected, Request.class))
                .isInstanceOf(com.fasterxml.jackson.databind.JsonMappingException.class);
        injected.remove("participants");
        ((com.fasterxml.jackson.databind.node.ObjectNode) injected.path("sources").get(0).path("node"))
                .put("publicKey", "attacker");
        assertThatThrownBy(() -> json.treeToValue(injected, Request.class))
                .isInstanceOf(com.fasterxml.jackson.databind.JsonMappingException.class);
    }

    @Test void rejectsUnscopedMembersDuplicateSourcesAndConflictingProjects() {
        var valid = validRequest();
        assertThatThrownBy(() -> new Request(List.of(new Source(a, "a.csv", null), new Source(b, "other.csv", null)), valid.features()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Request(List.of(valid.sources().get(0), valid.sources().get(0)), valid.features()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Request(List.of(valid.sources().get(0), valid.sources().get(1),
                new Source(new Node("a", "other-project"), "extra.csv", null)), valid.features()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Request(List.of(valid.sources().get(0), valid.sources().get(1),
                new Source(a, "extra.csv", null)), valid.features()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Request(valid.sources(), List.of(valid.features().get(0), valid.features().get(0))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Source(a, "../private.csv", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Feature("age", FeatureType.continuous,
                List.of(new Member("a", "a.csv", "age"), new Member("a", "other.csv", "age"))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private Request validRequest() {
        return new Request(List.of(new Source(a, "a.csv", null), new Source(b, "b.csv", null)),
                List.of(new Feature("age", FeatureType.continuous,
                        List.of(new Member("a", "a.csv", "age"), new Member("b", "b.csv", "age")))));
    }
}
