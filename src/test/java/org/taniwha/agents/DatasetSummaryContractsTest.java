package org.taniwha.agents;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.taniwha.agents.DatasetSummaryContracts.*;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.*;

class DatasetSummaryContractsTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void canonicalizesScopeAndRoundTripsTheExplicitContract() throws Exception {
        var request = new Request(" project-1 ", " node-1 ", " clinical.csv ", List.of(" Age "),
                List.of(new Filter(" Age ", Comparison.BETWEEN, List.of("18", "65"))));
        assertThat(request.projectId()).isEqualTo("project-1");
        assertThat(request.nodeId()).isEqualTo("node-1");
        assertThat(request.fileName()).isEqualTo("clinical.csv");
        assertThat(request.variables()).containsExactly(" Age ");
        assertThat(json.readValue(json.writeValueAsString(request), Request.class)).isEqualTo(request);
        assertThat(Request.class.getRecordComponents()).extracting(c -> c.getName())
                .containsExactly("projectId", "nodeId", "fileName", "variables", "filters");
        assertThat(Report.class.getRecordComponents()).extracting(c -> c.getName())
                .containsExactly("projectId", "nodeId", "fileName", "filtered", "features", "omissions",
                        "decisions", "messages");
        assertThat(Feature.class.getRecordComponents()).extracting(c -> c.getName())
                .containsExactly("name", "type", "count", "min", "max", "mean", "median");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "../x", "p/q", "a,b", "a\nb", "https://node", "a%2fb"})
    void rejectsNoncanonicalProjectAndNodeScopes(String scope) {
        assertThatThrownBy(() -> new Request(scope, "n", "x.csv", List.of("age"), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Request("p", scope, "x.csv", List.of("age"), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"../x.csv", "C:\\x.csv", "x/y.csv", "x%2fy.csv", "x?y.csv", "x\ny.csv"})
    void rejectsUnsafeFiles(String name) {
        assertThatThrownBy(() -> new Request("p", "n", name, List.of("age"), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void enforcesSelectionFilterAndValueBoundsWithoutSilentlyDroppingAnything() {
        List<String> thirty = IntStream.range(0, 30).mapToObj(i -> "v" + i).toList();
        var filter = new Filter("age", Comparison.EQUAL, List.of("18"));
        assertThat(new Request("p", "n", "x.csv", thirty, java.util.Collections.nCopies(8, filter)).variables())
                .hasSize(30);
        for (List<String> variables : List.of(List.of("age", "age"), List.of(" "),
                IntStream.range(0, 31).mapToObj(i -> "v" + i).toList())) {
            assertThatThrownBy(() -> new Request("p", "n", "x.csv", variables, null))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(new Request("p", "n", "x.csv", null, null).variables()).isEmpty();
        assertThat(new Request("p", "n", "x.csv", List.of(), null).variables()).isEmpty();
        assertThatThrownBy(() -> new Request("p", "n", "x.csv", thirty, java.util.Collections.nCopies(9, filter)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Filter("age", Comparison.BETWEEN, List.of("1")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Filter("age", Comparison.EQUAL, List.of("1", "2")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Filter("age", null, List.of("1")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Filter("age", Comparison.EQUAL, List.of("")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void freezesCallerOwnedCollectionsAndDefaultsToNoFilters() throws Exception {
        var values = new ArrayList<>(List.of("18"));
        var filter = new Filter("age", Comparison.EQUAL, values);
        var variables = new ArrayList<>(List.of("age"));
        var filters = new ArrayList<>(List.of(filter));
        var request = new Request("p", "n", "x.csv", variables, filters);
        values.clear();
        variables.clear();
        filters.clear();
        assertThat(filter.values()).containsExactly("18");
        assertThat(request.variables()).containsExactly("age");
        assertThat(request.filters()).containsExactly(filter);
        assertThatThrownBy(request.filters()::clear).isInstanceOf(UnsupportedOperationException.class);
        assertThat(new Request("p", "n", "x.csv", List.of("age"), null).filters()).isEmpty();
        assertThat(json.readValue("{\"projectId\":\"p\",\"nodeId\":\"n\",\"fileName\":\"x.csv\"}", Request.class).variables())
                .isEmpty();
        var decisions = new ArrayList<>(List.of(new Decision("summary", "RELEASED")));
        var report = new Report("p", "n", "x.csv", false, List.of(), List.of(), decisions, List.of());
        decisions.clear();
        assertThat(report.decisions()).containsExactly(new Decision("summary", "RELEASED"));
        for (List<?> list : List.of(report.features(), report.omissions(), report.decisions(), report.messages())) {
            assertThatThrownBy(list::clear).isInstanceOf(UnsupportedOperationException.class);
        }
    }
}
