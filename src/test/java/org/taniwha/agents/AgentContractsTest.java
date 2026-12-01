package org.taniwha.agents;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.InvalidTypeIdException;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.taniwha.agents.AgentContracts.*;
import org.taniwha.tools.dto.DiscoveryToolContracts.*;
import org.taniwha.tools.dto.NodeToolContracts.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.*;

class AgentContractsTest {
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    static Stream<Command> commands() {
        Node node = new Node("node-1", "project-1");
        return Stream.of(new Capabilities(), new Projects(), new ListNodes(new NodeQuery("project-1")),
                new Metadata(node), new Fdp(new FdpQuery(node, FdpResource.ROOT, null)));
    }

    @ParameterizedTest
    @MethodSource("commands")
    void roundTripsOnlyTheDeclaredWireCommand(Command command) throws Exception {
        String encoded = json.writerFor(Command.class).writeValueAsString(command);
        assertThat(json.readTree(encoded).path("tool").asText()).isEqualTo(command.toolName());
        assertThat(json.readTree(encoded).has("toolName")).isFalse();
        assertThat(json.readValue(encoded, Command.class)).isEqualTo(command);
    }

    @ParameterizedTest
    @ValueSource(strings = {"unknown", "nodes.connect", "nodes.fdp_publish", "nodes.health",
            "nodes.dcat_raw", "java.lang.Runtime"})
    void rejectsUnknownMutationAndNonAllowlistedDiscriminators(String tool) {
        assertThatThrownBy(() -> json.readValue("{\"tool\":\"" + tool + "\"}", Command.class))
                .isInstanceOf(InvalidTypeIdException.class);
    }

    @Test
    void defaultsTrimsAndExposesOnlyRequestScope() throws Exception {
        assertThat(json.readValue("{}", InspectionRequest.class)).isEqualTo(new InspectionRequest(null, 1));
        assertThat(json.readValue("{\"projectId\":\"  \",\"maxNodes\":null}", InspectionRequest.class))
                .isEqualTo(new InspectionRequest(null, 1));
        assertThat(new InspectionRequest(" project-1 ", 3).projectId()).isEqualTo("project-1");
        assertThat(InspectionRequest.class.getRecordComponents()).extracting(c -> c.getName())
                .containsExactly("projectId", "maxNodes");
        assertThat(json.valueToTree(new InspectionRequest(null, null)).properties())
                .extracting(entry -> entry.getKey()).containsExactlyInAnyOrder("projectId", "maxNodes");
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 4, Integer.MAX_VALUE})
    void enforcesBoundsInConstructionJsonAndValidationAnnotations(int maxNodes) {
        assertThatThrownBy(() -> new InspectionRequest(null, maxNodes))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> json.readValue("{\"maxNodes\":" + maxNodes + "}", InspectionRequest.class))
                .hasRootCauseInstanceOf(IllegalArgumentException.class);
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            assertThat(factory.getValidator().validateValue(InspectionRequest.class, "maxNodes", maxNodes))
                    .hasSize(1);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3})
    void acceptsEveryAllowedNodeLimit(int maxNodes) throws Exception {
        assertThat(json.readValue("{\"maxNodes\":" + maxNodes + "}", InspectionRequest.class).maxNodes())
                .isEqualTo(maxNodes);
    }

    @Test
    void reportCopiesAndFreezesEveryList() {
        var projects = new ArrayList<>(List.of(new ProjectSummary("p", "Project", "Description")));
        var nodes = new ArrayList<>(List.of(new NodeCheck("n", "Node", true, false)));
        var failures = new ArrayList<>(List.of(new StepFailure("nodes.metadata", "n", null)));
        var messages = new ArrayList<>(List.of(new MessageTrace("a", "b", "REQUEST", "c",
                "r", null, "nodes.metadata", Instant.EPOCH)));
        var report = new InspectionReport("c", RunState.PARTIAL, null, projects, nodes, failures, messages);
        projects.clear();
        nodes.clear();
        failures.clear();
        messages.clear();
        for (List<?> list : List.of(report.projects(), report.nodes(), report.failures(), report.messages())) {
            assertThat(list).hasSize(1);
            assertThatThrownBy(list::clear).isInstanceOf(UnsupportedOperationException.class);
        }
    }
}
