package org.taniwha.agents.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import org.junit.jupiter.api.Test;
import org.taniwha.tools.ToolCallContext;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.taniwha.agents.platform.PlatformContracts.*;

class PlatformContractsTest {
    private final ObjectMapper json = new ObjectMapper();
    private final Scope project = new Scope(ScopeKind.PROJECT, "p1");
    private final Step step = new Step("schema.get", 1, NullNode.instance);

    @Test
    void scopeAndStepRejectInvalidContracts() {
        assertThatThrownBy(() -> new Scope(ScopeKind.PROJECT, " ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Scope(ScopeKind.PROJECT, "../other")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Scope(ScopeKind.GLOBAL, "p1")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Step("getUser", 1, NullNode.instance)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Step("schema.get", 0, NullNode.instance)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Step("schema.get", 1, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Step("csv.reformat", 1, json.getNodeFactory().textNode("x".repeat(MAX_INPUT_BYTES))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void planCopiesInputTreesAndStepLists() {
        var input = json.createObjectNode().put("value", "before");
        var original = new Step("csv.reformat", 1, input);
        var list = new ArrayList<>(List.of(original));
        var plan = new PlanRequest(project, list);
        input.put("value", "after");
        list.clear();
        ((com.fasterxml.jackson.databind.node.ObjectNode) plan.steps().get(0).input()).put("value", "changed");
        assertThat(plan.steps().get(0).input().path("value").asText()).isEqualTo("before");
        assertThatThrownBy(() -> plan.steps().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void planBoundsIncludeAllStepsAndJsonOverhead() {
        assertThatThrownBy(() -> new PlanRequest(project, List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PlanRequest(project, Collections.nCopies(13, step))).isInstanceOf(IllegalArgumentException.class);
        var half = new Step("csv.reformat", 1, json.getNodeFactory().textNode("x".repeat(MAX_INPUT_BYTES / 2)));
        assertThatThrownBy(() -> new PlanRequest(project, List.of(half, half))).isInstanceOf(IllegalArgumentException.class);
        var unicode = new Step("csv.reformat", 1, json.getNodeFactory().textNode("\u00e9".repeat(MAX_INPUT_BYTES / 4)));
        assertThatThrownBy(() -> new PlanRequest(project, List.of(unicode, unicode))).isInstanceOf(IllegalArgumentException.class);
        assertThat(new PlanRequest(project, Collections.nCopies(12, step)).steps()).hasSize(12);
    }

    @Test
    void approvedPlansRequireSeparateHostContexts() {
        var first = ToolCallContext.readOnly(null);
        var second = ToolCallContext.readOnly(null);
        var plan = new ApprovedPlan("plan", project, List.of(step, step), List.of(first, second), Instant.now().plusSeconds(60));
        assertThat(plan.contexts()).containsExactly(first, second);
        assertThatThrownBy(() -> plan.contexts().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> new ApprovedPlan("plan", project, List.of(step, step), List.of(first, first), Instant.now()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ApprovedPlan("plan", project, List.of(step), List.of(), Instant.now()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(ApprovedPlan.class.isAnnotationPresent(com.fasterxml.jackson.annotation.JsonIgnoreType.class)).isTrue();
    }

    @Test
    void transportHasNoCredentialOrContextFields() throws Exception {
        assertThat(json.writeValueAsString(new PlanRequest(project, List.of(step))))
                .doesNotContain("authentication", "credential", "context", "userToken", "kerberosTgt");
    }
}
