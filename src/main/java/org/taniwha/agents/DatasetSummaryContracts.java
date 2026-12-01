package org.taniwha.agents;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.taniwha.tools.dto.FilterToolContracts.FeatureType;
import org.taniwha.tools.dto.NodeToolContracts;

import java.util.List;

public final class DatasetSummaryContracts {
    private DatasetSummaryContracts() { }

    public enum Comparison { EQUAL, GREATER, LESS, BETWEEN }

    public record Request(@NotBlank @Size(max = 128) String projectId,
                          @NotBlank @Size(max = 200) String nodeId,
                          @NotBlank @Size(max = 255) String fileName,
                          @Size(max = 30) List<@NotBlank String> variables,
                          @Valid @Size(max = 8) List<@NotNull @Valid Filter> filters) {
        public Request {
            projectId = NodeToolContracts.identifier(projectId);
            if (projectId.length() > 128) throw new IllegalArgumentException("Invalid project ID");
            nodeId = NodeToolContracts.identifier(nodeId);
            fileName = NodeToolContracts.fileName(fileName);
            if (variables == null) variables = List.of();
            if (variables.size() > 30
                    || variables.stream().anyMatch(value -> !validFeatureName(value))
                    || variables.stream().distinct().count() != variables.size()) {
                throw new IllegalArgumentException("Supply at most 30 distinct exact variable names");
            }
            variables = List.copyOf(variables);
            if (filters == null) filters = List.of();
            if (filters.size() > 8 || filters.stream().anyMatch(value -> value == null)) {
                throw new IllegalArgumentException("Supply at most 8 explicit filters");
            }
            filters = List.copyOf(filters);
        }
    }

    public record Filter(@NotBlank String feature, @NotNull Comparison comparison,
                         @NotNull @Size(min = 1, max = 2) List<@NotNull String> values) {
        public Filter {
            if (!validFeatureName(feature) || comparison == null) {
                throw new IllegalArgumentException("An exact feature name and comparison are required");
            }
            int size = comparison == Comparison.BETWEEN ? 2 : 1;
            if (values == null || values.size() != size
                    || values.stream().anyMatch(value -> value == null || value.isBlank()
                    || value.length() > 1000 || value.chars().anyMatch(Character::isISOControl))) {
                throw new IllegalArgumentException("Invalid comparison values");
            }
            values = List.copyOf(values);
        }
    }

    public record Feature(String name, FeatureType type, Long count,
                          Double min, Double max, Double mean, Double median) { }

    public record Omission(String name, String reason) { }

    public record Decision(String operation, String reason) { }

    public record Report(String projectId, String nodeId, String fileName, boolean filtered,
                         List<Feature> features, List<Omission> omissions,
                         List<Decision> decisions, List<AgentContracts.MessageTrace> messages) {
        public Report {
            features = List.copyOf(features);
            omissions = List.copyOf(omissions);
            decisions = List.copyOf(decisions);
            messages = List.copyOf(messages);
        }
    }

    private static boolean validFeatureName(String name) {
        return name != null && !name.isBlank() && name.length() <= 1000
                && name.chars().noneMatch(Character::isISOControl);
    }
}
