package org.taniwha.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.taniwha.tools.dto.FilterToolContracts.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;

class FilterToolContractsTest {
    private final ObjectMapper mapper = new ObjectMapper();

    private Condition equal(String value) {
        return new Condition(Comparison.EQUAL, FeatureType.CATEGORICAL, List.of(value));
    }

    @Test
    void agentListOfStringsBecomesTheActualNodeScalarWireStructure() throws Exception {
        var document = mapper.readValue("""
                {"operator":"AND","conditions":{"Age":{"conditions":[
                  {"type":"greater","filterType":"continuous","values":["18"]}
                ],"operators":[]}}}
                """, FilterDocument.class);
        JsonNode actual = mapper.valueToTree(document.wire());
        assertThat(actual).isEqualTo(
                mapper.readTree("""
                        {"operator":"AND","conditions":{"Age":{"conditions":[
                          {"type":"greater","filterType":"continuous","value":"18"}
                        ],"operators":[]}}}
                        """));
        assertThat(document.conditions().get("Age").conditions().get(0).values()).containsExactly("18");
    }

    @Test
    void betweenKeepsTwoStringsAndLogicalOperatorsKeepTheirOrder() throws Exception {
        var between = new Condition(Comparison.BETWEEN, FeatureType.DATE, List.of("2026-01-01", "2026-12-31"));
        var less = new Condition(Comparison.LESS, FeatureType.CONTINUOUS, List.of("1,234.50"));
        var feature = new FeatureFilter(List.of(between, less, equal(" A ")),
                List.of(LogicalOperator.OR, LogicalOperator.AND));
        assertThat(between.toWire()).containsEntry("value", List.of("2026-01-01", "2026-12-31"));
        assertThat(less.toWire()).containsEntry("value", "1,234.50");
        assertThat(equal(" A ").toWire()).containsEntry("value", " A ");
        assertThat(feature.wire()).containsEntry("operators", List.of("OR", "AND"));
        var document = new FilterDocument(LogicalOperator.OR, Map.of("Feature (source.csv)", feature));
        assertThat(document.wire()).containsEntry("operator", "OR");
        assertThat(mapper.readValue(mapper.writeValueAsString(document), FilterDocument.class)).isEqualTo(document);
    }

    @Test
    void emptyConditionsAlwaysMeanNoFilterAndNullOperatorDefaultsToAnd() {
        assertThat(new FilterDocument(LogicalOperator.OR, Map.of()).wire()).isEmpty();
        assertThat(new FilterDocument(null, Map.of()).operator()).isEqualTo(LogicalOperator.AND);
        var document = new FilterDocument(null, Map.of("Category", new FeatureFilter(List.of(equal("x")), List.of())));
        assertThat(document.wire()).containsEntry("operator", "AND");
    }

    @Test
    void scalarComparisonsRequireExactlyOneValueAndBetweenExactlyTwo() {
        for (Comparison comparison : List.of(Comparison.EQUAL, Comparison.GREATER, Comparison.LESS)) {
            assertThat(new Condition(comparison, FeatureType.CONTINUOUS, List.of("18")).toWire())
                    .containsEntry("type", comparison.wire()).containsEntry("value", "18");
            assertThatThrownBy(() -> new Condition(comparison, FeatureType.DATE, List.of()))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new Condition(comparison, FeatureType.DATE, List.of("a", "b")))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> new Condition(Comparison.BETWEEN, FeatureType.DATE, List.of("a")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Condition(Comparison.BETWEEN, FeatureType.DATE, List.of("a", "b", "c")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new Condition(Comparison.BETWEEN, FeatureType.CONTINUOUS, List.of("1", "1")).toWire())
                .containsEntry("value", List.of("1", "1"));
    }

    @Test
    void categoricalSupportsOnlyEqualAndNullInputsAreRejected() {
        for (Comparison comparison : List.of(Comparison.GREATER, Comparison.LESS, Comparison.BETWEEN)) {
            assertThatThrownBy(() -> new Condition(comparison, FeatureType.CATEGORICAL, List.of("a")))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> new Condition(null, FeatureType.DATE, List.of("a"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Condition(Comparison.EQUAL, null, List.of("a"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Condition(Comparison.EQUAL, FeatureType.DATE, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Condition(Comparison.EQUAL, FeatureType.DATE, Arrays.asList((String) null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FilterDocument(null, null)).isInstanceOf(IllegalArgumentException.class);
        var nullFeature = new LinkedHashMap<String, FeatureFilter>();
        nullFeature.put("Age", null);
        assertThatThrownBy(() -> new FilterDocument(null, nullFeature)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FilterDocument(null, Map.of(" ", new FeatureFilter(List.of(equal("x")), List.of()))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void operatorsMustNumberExactlyOneFewerThanNonNullConditions() {
        var condition = equal("x");
        assertThatThrownBy(() -> new FeatureFilter(List.of(), List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FeatureFilter(null, List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FeatureFilter(Arrays.asList((Condition) null), List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FeatureFilter(List.of(condition), null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FeatureFilter(List.of(condition), List.of(LogicalOperator.AND))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FeatureFilter(List.of(condition, condition), List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FeatureFilter(List.of(condition, condition), Arrays.asList((LogicalOperator) null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void contractsDefensivelyCopyCollectionsAndEnforceSizeBounds() {
        var values = new ArrayList<>(List.of("x"));
        var condition = new Condition(Comparison.EQUAL, FeatureType.CATEGORICAL, values);
        values.set(0, "changed");
        var conditions = new ArrayList<>(List.of(condition));
        var operators = new ArrayList<LogicalOperator>();
        var feature = new FeatureFilter(conditions, operators);
        conditions.clear();
        operators.add(LogicalOperator.OR);
        var features = new LinkedHashMap<String, FeatureFilter>();
        features.put("Category", feature);
        var document = new FilterDocument(null, features);
        features.clear();
        assertThat(condition.values()).containsExactly("x");
        assertThat(feature.conditions()).containsExactly(condition);
        assertThat(feature.operators()).isEmpty();
        assertThat(document.conditions()).containsOnlyKeys("Category");
        assertThatThrownBy(() -> document.conditions().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> new Condition(Comparison.EQUAL, FeatureType.DATE, List.of("x".repeat(10001))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FeatureFilter(java.util.Collections.nCopies(101, condition),
                java.util.Collections.nCopies(100, LogicalOperator.AND))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void schemasExposeStringListsAndExactEnumWireValuesAndValidationAcceptsAValidDocument() {
        var schema = ToolSchemas.schema(FilterDocument.class).toString();
        assertThat(schema).contains("values", "equal", "greater", "less", "between", "categorical", "continuous", "date");
        assertThat(schema).doesNotContain("GREATER", "CATEGORICAL");
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var document = new FilterDocument(null, Map.of("Category", new FeatureFilter(List.of(equal("x")), List.of())));
            assertThat(factory.getValidator().validate(document)).isEmpty();
        }
    }
}
