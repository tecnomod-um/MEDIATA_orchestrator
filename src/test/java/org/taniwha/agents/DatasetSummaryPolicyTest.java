package org.taniwha.agents;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.stereotype.Component;
import org.taniwha.agents.DatasetSummaryContracts.*;
import org.taniwha.tools.dto.FilterToolContracts.FeatureType;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

class DatasetSummaryPolicyTest {
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final DatasetSummaryPolicy policy = new DatasetSummaryPolicy();

    private JsonNode baseline() throws Exception {
        return json.readTree("""
                [{"fileName":"clinical.csv","disclosureWithheld":false,
                  "disclosurePolicyVersion":4,"disclosureMode":"WHOLE_DATASET",
                  "continuousFeatures":[{"featureName":"age","count":12,"min":18,"max":80,
                    "mean":42.5,"median":40,"histogram":[12345],"outliers":[99999],
                    "valueCounts":[{"value":99999,"count":1}]}],
                  "categoricalFeatures":[{"featureName":"group","count":12,
                    "mode":"SECRET_CATEGORY","categoryCounts":{"SECRET_CATEGORY":12}}],
                  "dateFeatures":[{"featureName":"visit","count":10,"earliestDate":"1901-01-01",
                    "mean":"1902-01-01","median":"1903-01-01","outliers":["1904-01-01"]}],
                  "omittedFeatures":[{"featureName":"private","count":3,"type":"continuous",
                    "countsReleased":true,"reason":"SECRET_OMISSION"}],
                  "featureTypes":{"invented":"continuous","group":"continuous"},
                  "message":"SECRET_MESSAGE","rows":[{"secret":"SECRET_ROW"}]}]
                """);
    }

    private Request request(List<String> variables, Filter... filters) {
        return new Request("project-1", "node-1", "clinical.csv", variables, List.of(filters));
    }

    private Filter filter(String name, Comparison comparison, String... values) {
        return new Filter(name, comparison, List.of(values));
    }

    @Test
    void isAnInjectablePolicyAndProfilesOnlyTheExplicitScope() {
        assertThat(DatasetSummaryPolicy.class.isAnnotationPresent(Component.class)).isTrue();
        var result = policy.profileRequest(request(List.of("age")));
        assertThat(result.node().projectId()).isEqualTo("project-1");
        assertThat(result.node().nodeId()).isEqualTo("node-1");
        assertThat(result.fileNames()).containsExactly("clinical.csv");
    }

    @Test
    void reportsOnlyAllowlistedSelectedReleasedStatisticsAndPreservesTrace() throws Exception {
        var decision = new Decision("summary", "RELEASED");
        var message = new AgentContracts.MessageTrace("a", "b", "INFORM", "c", "r", null,
                "summary", Instant.EPOCH);
        var request = request(List.of("visit", "age", "group", "private"));
        policy.validate(request, baseline());
        Report report = policy.report(request, baseline(), List.of(decision), List.of(message));
        assertThat(report.projectId()).isEqualTo("project-1");
        assertThat(report.nodeId()).isEqualTo("node-1");
        assertThat(report.fileName()).isEqualTo("clinical.csv");
        assertThat(report.filtered()).isFalse();
        assertThat(report.features()).containsExactly(
                new Feature("visit", FeatureType.DATE, 10L, null, null, null, null),
                new Feature("age", FeatureType.CONTINUOUS, 12L, 18.0, 80.0, 42.5, 40.0),
                new Feature("group", FeatureType.CATEGORICAL, 12L, null, null, null, null));
        assertThat(report.omissions()).containsExactly(new Omission("private", DatasetSummaryPolicy.SUPPRESSED));
        assertThat(report.decisions()).containsExactly(decision);
        assertThat(report.messages()).containsExactly(message);
        String encoded = json.writeValueAsString(report);
        assertThat(encoded).contains("\"type\":\"date\"", "\"type\":\"continuous\"")
                .doesNotContain("SECRET", "1901", "1902", "1903", "1904", "99999", "12345",
                        "histogram", "categoryCounts", "outliers", "valueCounts", "countsReleased");
        assertThat(policy.report(request(List.of("age")), baseline(), List.of(), List.of()).features())
                .extracting(Feature::name).containsExactly("age");
    }

    @Test
    void convertsOnlyExplicitFiltersUsingReleasedTypesAndAndSemantics() throws Exception {
        var request = request(List.of("age"), filter("age", Comparison.GREATER, "18"),
                filter("age", Comparison.LESS, "65"), filter("group", Comparison.EQUAL, "explicit"),
                filter("visit", Comparison.BETWEEN, "2024-01-01", "2024-12-31"));
        var result = policy.filterRequest(request, baseline());
        assertThat(result.node()).isEqualTo(policy.profileRequest(request).node());
        assertThat(result.multipleFileFilters()).hasSize(1);
        var dataset = result.multipleFileFilters().get(0);
        assertThat(dataset.fileName()).isEqualTo("clinical.csv");
        assertThat(dataset.featureTypes()).isEmpty();
        JsonNode wire = json.valueToTree(dataset.wire());
        assertThat(wire.at("/filters/operator").asText()).isEqualTo("AND");
        assertThat(wire.at("/filters/conditions").size()).isEqualTo(3);
        assertThat(wire.at("/filters/conditions/age/conditions/0/value").asText()).isEqualTo("18");
        assertThat(wire.at("/filters/conditions/age/conditions/0/type").asText()).isEqualTo("greater");
        assertThat(wire.at("/filters/conditions/age/operators/0").asText()).isEqualTo("AND");
        assertThat(wire.at("/filters/conditions/group/conditions/0/filterType").asText()).isEqualTo("categorical");
        assertThat(wire.at("/filters/conditions/visit/conditions/0/filterType").asText()).isEqualTo("date");
        assertThat(wire.at("/filters/conditions/visit/conditions/0/value").size()).isEqualTo(2);
        assertThat(policy.report(request, baseline(), List.of(), List.of()).filtered()).isTrue();
    }

    @Test
    void noFiltersStillValidatesVariablesAndNeverInventsCriteria() throws Exception {
        var valid = request(List.of("age"));
        policy.validate(valid, baseline());
        assertThat(policy.filterRequest(valid, baseline()).multipleFileFilters().get(0).filters().wire()).isEmpty();
        for (String invalid : List.of("Age", "age ", "invented", "SECRET_ROW")) {
            var request = request(List.of(invalid));
            assertThatThrownBy(() -> policy.validate(request, baseline())).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> policy.filterRequest(request, baseline())).isInstanceOf(IllegalArgumentException.class);
        }
        for (String invalid : List.of("Age", "private", "invented")) {
            assertThatThrownBy(() -> policy.filterRequest(
                    request(List.of("age"), filter(invalid, Comparison.EQUAL, "1")), baseline()))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"NaN", "Infinity", "1,2", "1e3", "0x10", "18;exit()", "1 + 1", " 18", "2024-01-01"})
    void rejectsAmbiguousOrExecutableNumericValuesWithoutEchoingThem(String value) throws Exception {
        JsonNode data = baseline();
        assertThatThrownBy(() -> policy.validate(
                request(List.of("age"), filter("age", Comparison.EQUAL, value)), data))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("A plain decimal value is required");
    }

    @Test
    void validatesNumericOrderingWithBigDecimalAndBoundsTheNodeDoubleRepresentation() throws Exception {
        JsonNode data = baseline();
        policy.validate(request(List.of("age"), filter("age", Comparison.BETWEEN, "-1.25", ".5")), data);
        policy.validate(request(List.of("age"), filter("age", Comparison.BETWEEN, "1", "1.0")), data);
        assertThatThrownBy(() -> policy.validate(request(List.of("age"),
                filter("age", Comparison.BETWEEN, "1.0000000000000000001", "1.0000000000000000000")), data))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> policy.validate(request(List.of("age"),
                filter("age", Comparison.EQUAL, "9".repeat(400))), data)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> policy.validate(request(List.of("age"),
                filter("age", Comparison.EQUAL, "0." + "0".repeat(400) + "1")), data))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2023-02-29", "2024-02-30", "2024-13-01", "01/02/2024", "2024-1-01",
            "2024-01-01T00:00:00Z", "18", "0000-01-01"})
    void rejectsInvalidAmbiguousOrNonCalendarDateValues(String value) throws Exception {
        JsonNode data = baseline();
        assertThatThrownBy(() -> policy.validate(request(List.of("age"),
                filter("visit", Comparison.EQUAL, value)), data)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void checksOrderedLeapDayRangesAndCategoricalComparisonMismatch() throws Exception {
        JsonNode data = baseline();
        policy.validate(request(List.of("age"), filter("visit", Comparison.BETWEEN, "2024-02-29", "2024-03-01")), data);
        assertThatThrownBy(() -> policy.validate(request(List.of("age"),
                filter("visit", Comparison.BETWEEN, "2024-03-01", "2024-02-29")), data))
                .isInstanceOf(IllegalArgumentException.class);
        for (Comparison comparison : List.of(Comparison.GREATER, Comparison.LESS, Comparison.BETWEEN)) {
            List<String> values = comparison == Comparison.BETWEEN ? List.of("a", "b") : List.of("a");
            assertThatThrownBy(() -> policy.validate(request(List.of("age"),
                    new Filter("group", comparison, values)), data)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void globalAndFeatureSuppressionWinOverApparentlyReleasedStatsAndOmissionCounts() throws Exception {
        JsonNode data = baseline();
        ((ObjectNode) data.get(0)).put("disclosureWithheld", true)
                .put("disclosurePolicyVersion", 2).put("disclosureMode", "COHORT_AGGREGATES");
        var selected = request(List.of("age", "private"));
        var report = policy.report(selected, data, List.of(), List.of());
        assertThat(report.features()).isEmpty();
        assertThat(report.omissions()).containsExactly(new Omission("age", "SUPPRESSED"), new Omission("private", "SUPPRESSED"));
        assertThatThrownBy(() -> policy.validate(request(List.of("age"), filter("age", Comparison.EQUAL, "18")), data))
                .isInstanceOf(IllegalArgumentException.class);
        JsonNode featureSuppressed = baseline();
        ((ObjectNode) featureSuppressed.get(0).path("continuousFeatures").get(0)).put("featureName", "private");
        assertThat(policy.report(request(List.of("private")), featureSuppressed, List.of(), List.of()).features()).isEmpty();
        assertThatThrownBy(() -> policy.validate(request(List.of("private"),
                filter("private", Comparison.EQUAL, "3")), featureSuppressed)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void missingAndUntrustworthyCountsAreNullNotInventedOrSummed() throws Exception {
        JsonNode data = baseline();
        ObjectNode stats = (ObjectNode) data.get(0).path("continuousFeatures").get(0);
        for (String value : List.of("null", "-1", "1.5", "\"12\"", "9223372036854775808")) {
            stats.set("count", json.readTree(value));
            assertThat(policy.report(request(List.of("age")), data, List.of(), List.of()).features().get(0).count()).isNull();
        }
        stats.remove("count");
        stats.put("mean", "SECRET_STAT");
        stats.put("min", Double.NaN);
        var feature = policy.report(request(List.of("age")), data, List.of(), List.of()).features().get(0);
        assertThat(feature.count()).isNull();
        assertThat(feature.mean()).isNull();
        assertThat(feature.min()).isNull();
        stats.put("count", 12).put("countsReleased", false).put("histogramStatus", "WITHHELD");
        feature = policy.report(request(List.of("age")), data, List.of(), List.of()).features().get(0);
        assertThat(feature.count()).isNull();
        assertThat(feature.max()).isEqualTo(80.0);
        assertThat(policy.report(request(List.of("missing")), data, List.of(), List.of()).omissions())
                .containsExactly(new Omission("missing", "NOT_RELEASED"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "{}", "[]", "[{\"fileName\":\"other.csv\"}]",
            "[{\"fileName\":\"clinical.csv\"},{\"fileName\":\"clinical.csv\"}]",
            "[{\"fileName\":\"other.csv\"},{\"fileName\":\"clinical.csv\"}]",
            "{\"data\":[{\"fileName\":\"clinical.csv\"}]}",
            "[{\"fileName\":\"clinical.csv\",\"continuousFeatures\":{}}]",
            "[{\"fileName\":\"clinical.csv\",\"disclosureWithheld\":\"false\"}]",
            "[{\"fileName\":\"clinical.csv\",\"continuousFeatures\":[{\"name\":\"age\"}]}]",
            "[{\"fileName\":\"clinical.csv\",\"continuousFeatures\":[{\"featureName\":\"age\"}],\"dateFeatures\":[{\"featureName\":\"age\"}]}]"})
    void rejectsWrongFileEnvelopesMultipleFilesAndAmbiguousMetadata(String payload) throws Exception {
        JsonNode data = json.readTree(payload);
        if (data.isArray()) {
            for (JsonNode item : data) {
                if (item.isObject()) ((ObjectNode) item).put("disclosurePolicyVersion", 4).put("disclosureMode", "WHOLE_DATASET");
            }
        }
        var request = request(List.of("age"));
        assertThatThrownBy(() -> policy.validate(request, data)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> policy.report(request, data, List.of(), List.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void emptySelectionDiscoversOnlyReleasedAndOmittedNamesInSortedOrder() throws Exception {
        var request = request(List.of());
        policy.validate(request, baseline());
        var report = policy.report(request, baseline(), List.of(), List.of());
        assertThat(report.features()).extracting(Feature::name).containsExactly("age", "group", "visit");
        assertThat(report.omissions()).containsExactly(new Omission("private", "SUPPRESSED"));
        assertThat(report.decisions()).isEmpty();
        JsonNode data = baseline();
        ((ObjectNode) data.get(0)).put("disclosureWithheld", true);
        report = policy.report(request, data, List.of(), List.of());
        assertThat(report.features()).isEmpty();
        assertThat(report.omissions()).extracting(Omission::name).containsExactly("age", "group", "private", "visit");
    }

    @Test
    void overviewClipsToThirtyWithoutInventingNamesOrLeakingUnselectedMetadata() throws Exception {
        JsonNode data = baseline();
        var continuous = ((ObjectNode) data.get(0)).putArray("continuousFeatures");
        for (int i = 40; i >= 0; i--) continuous.addObject().put("featureName", String.format("field%02d", i)).put("count", 12);
        var inputDecisions = List.of(new Decision("summary", "RELEASED"));
        var report = policy.report(request(List.of()), data, inputDecisions, List.of());
        assertThat(report.features()).hasSize(30);
        assertThat(report.features().get(0).name()).isEqualTo("field00");
        assertThat(report.features().get(29).name()).isEqualTo("field29");
        assertThat(report.omissions()).isEmpty();
        assertThat(report.decisions()).containsExactly(new Decision("summary", "RELEASED"),
                new Decision("scope", "VARIABLES_LIMITED_TO_30"));
        assertThat(inputDecisions).hasSize(1);
    }

    @Test
    void acceptsOnlyTheTwoInspectedDisclosureVersionModePairs() throws Exception {
        JsonNode data = baseline();
        ObjectNode profile = (ObjectNode) data.get(0);
        for (int version : List.of(4, 2)) {
            profile.put("disclosurePolicyVersion", version)
                    .put("disclosureMode", version == 4 ? "WHOLE_DATASET" : "COHORT_AGGREGATES");
            policy.validate(request(List.of()), data);
            assertThat(policy.report(request(List.of("age")), data, List.of(), List.of()).features()).hasSize(1);
            assertThat(policy.filterRequest(request(List.of(), filter("age", Comparison.GREATER, "18")), data)
                    .multipleFileFilters()).hasSize(1);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"disclosurePolicyVersion\":0,\"disclosureMode\":\"COHORT_AGGREGATES\"}",
            "{\"disclosurePolicyVersion\":1,\"disclosureMode\":\"COHORT_AGGREGATES\"}",
            "{\"disclosurePolicyVersion\":3,\"disclosureMode\":\"COHORT_AGGREGATES\"}",
            "{\"disclosurePolicyVersion\":5,\"disclosureMode\":\"WHOLE_DATASET\"}",
            "{\"disclosurePolicyVersion\":2,\"disclosureMode\":\"WHOLE_DATASET\"}",
            "{\"disclosurePolicyVersion\":4,\"disclosureMode\":\"COHORT_AGGREGATES\"}",
            "{\"disclosurePolicyVersion\":4}", "{\"disclosureMode\":\"WHOLE_DATASET\"}",
            "{\"disclosurePolicyVersion\":4.0,\"disclosureMode\":\"WHOLE_DATASET\"}",
            "{\"disclosurePolicyVersion\":\"4\",\"disclosureMode\":\"WHOLE_DATASET\"}",
            "{\"disclosurePolicyVersion\":4,\"disclosureMode\":\"SECRET_MODE\"}"})
    void rejectsLegacyUnknownAbsentAndMismatchedDisclosurePolicies(String fields) throws Exception {
        JsonNode data = baseline();
        ObjectNode profile = (ObjectNode) data.get(0);
        profile.remove(List.of("disclosurePolicyVersion", "disclosureMode"));
        profile.setAll((ObjectNode) json.readTree(fields));
        var request = request(List.of(), filter("age", Comparison.GREATER, "18"));
        assertThatThrownBy(() -> policy.validate(request, data))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Unsupported disclosure policy");
        assertThatThrownBy(() -> policy.filterRequest(request, data))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Unsupported disclosure policy");
        assertThatThrownBy(() -> policy.report(request, data, List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Unsupported disclosure policy");
    }
}
