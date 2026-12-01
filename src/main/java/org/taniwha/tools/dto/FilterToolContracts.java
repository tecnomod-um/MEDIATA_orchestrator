package org.taniwha.tools.dto;

import com.fasterxml.jackson.annotation.JsonValue;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class FilterToolContracts {
    private FilterToolContracts() { }

    public enum LogicalOperator {
        AND, OR;

        @JsonValue
        public String wire() { return name(); }
    }

    public enum Comparison {
        EQUAL("equal"), GREATER("greater"), LESS("less"), BETWEEN("between");

        private final String wire;
        Comparison(String wire) { this.wire = wire; }
        @JsonValue
        public String wire() { return wire; }
    }

    public enum FeatureType {
        CATEGORICAL("categorical"), CONTINUOUS("continuous"), DATE("date");

        private final String wire;
        FeatureType(String wire) { this.wire = wire; }
        @JsonValue
        public String wire() { return wire; }
    }

    @Schema(description = "Filter expression keyed by exact feature names. Empty conditions mean no filter. Values in each condition are always lists of strings.")
    public record FilterDocument(
            @Schema(defaultValue = "AND", description = "Logical operator across features; defaults to AND when omitted.") LogicalOperator operator,
            @NotNull @Valid @Size(max = 10000)
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxProperties = 10000)
            Map<@NotBlank @Size(max = 1000) String, @NotNull @Valid FeatureFilter> conditions) {
        public FilterDocument {
            operator = operator == null ? LogicalOperator.AND : operator;
            if (conditions == null || conditions.size() > 10000) {
                throw new IllegalArgumentException("Supply at most 10000 feature filters; conditions cannot be null");
            }
            var copy = new LinkedHashMap<String, FeatureFilter>();
            conditions.forEach((feature, filter) -> {
                if (feature == null || feature.isBlank() || feature.length() > 1000 || filter == null) {
                    throw new IllegalArgumentException("Each filter requires a non-blank feature name of at most 1000 characters and a feature filter");
                }
                copy.put(feature, filter);
            });
            conditions = Collections.unmodifiableMap(copy);
        }

        public Map<String, Object> wire() {
            if (conditions.isEmpty()) return Map.of();
            var features = new LinkedHashMap<String, Object>();
            conditions.forEach((name, filter) -> features.put(name, filter.wire()));
            return Map.of("operator", operator.wire(), "conditions", Collections.unmodifiableMap(features));
        }
    }

    @Schema(description = "Conditions for one feature, combined from left to right. Supply exactly one fewer logical operators than conditions.")
    public record FeatureFilter(
            @NotNull @Valid @Size(min = 1, max = 100)
            @ArraySchema(arraySchema = @Schema(requiredMode = Schema.RequiredMode.REQUIRED), minItems = 1, maxItems = 100)
            List<@NotNull @Valid Condition> conditions,
            @NotNull @Size(max = 99)
            @ArraySchema(arraySchema = @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                    description = "Exactly conditions.size - 1 AND/OR operators; an empty list for one condition."), maxItems = 99)
            List<@NotNull LogicalOperator> operators) {
        public FeatureFilter {
            if (conditions == null || conditions.isEmpty() || conditions.size() > 100
                    || conditions.stream().anyMatch(condition -> condition == null)) {
                throw new IllegalArgumentException("Supply 1 to 100 non-null conditions per feature");
            }
            if (operators == null || operators.size() != conditions.size() - 1
                    || operators.stream().anyMatch(operator -> operator == null)) {
                throw new IllegalArgumentException("Supply exactly one fewer non-null operators than conditions");
            }
            conditions = List.copyOf(conditions);
            operators = List.copyOf(operators);
        }

        public Map<String, Object> wire() {
            return Map.of("conditions", conditions.stream().map(Condition::toWire).toList(),
                    "operators", operators.stream().map(LogicalOperator::wire).toList());
        }
    }

    @Schema(description = "One comparison. Always supply values as a list of decimal, date, or category strings, never JSON numbers. Use one string for equal/greater/less and two ordered endpoints for between. Strings are passed unchanged to the node; parsing is node-owned. Categorical supports equal only.")
    public record Condition(
            @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Comparison type,
            @NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED) FeatureType filterType,
            @NotNull @Size(min = 1, max = 2)
            @ArraySchema(arraySchema = @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                    description = "List of strings for every comparison: one decimal/date/category string, or exactly two strings for between. Duplicate endpoints are allowed."),
                    minItems = 1, maxItems = 2)
            List<@NotNull @Size(max = 10000) String> values) {
        public Condition {
            if (type == null || filterType == null) {
                throw new IllegalArgumentException("Comparison type and feature type are required");
            }
            if (filterType == FeatureType.CATEGORICAL && type != Comparison.EQUAL) {
                throw new IllegalArgumentException("Categorical filters support equal only");
            }
            int count = type == Comparison.BETWEEN ? 2 : 1;
            if (values == null || values.size() != count
                    || values.stream().anyMatch(value -> value == null || value.length() > 10000)) {
                throw new IllegalArgumentException("Supply " + count + " non-null string values of at most 10000 characters");
            }
            values = List.copyOf(values);
        }

        public Map<String, Object> toWire() {
            Object value = type == Comparison.BETWEEN ? values : values.get(0);
            return Map.of("type", type.wire(), "filterType", filterType.wire(), "value", value);
        }
    }
}
