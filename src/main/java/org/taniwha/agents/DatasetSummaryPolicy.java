package org.taniwha.agents;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;
import org.taniwha.agents.DatasetSummaryContracts.*;
import org.taniwha.tools.dto.FilterToolContracts;
import org.taniwha.tools.dto.FilterToolContracts.FeatureType;
import org.taniwha.tools.dto.NodeToolContracts;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

@Component
public class DatasetSummaryPolicy {
    public static final String SUPPRESSED = "SUPPRESSED";
    public static final String NOT_RELEASED = "NOT_RELEASED";
    public static final String VARIABLES_LIMITED_TO_30 = "VARIABLES_LIMITED_TO_30";

    public NodeToolContracts.Datasets profileRequest(Request request) {
        requireRequest(request);
        return new NodeToolContracts.Datasets(node(request), List.of(request.fileName()));
    }

    public void validate(Request request, JsonNode baseline) {
        requireRequest(request);
        validate(request, released(request, baseline));
    }

    public NodeToolContracts.FilterDatasets filterRequest(Request request, JsonNode baseline) {
        requireRequest(request);
        Released released = released(request, baseline);
        validate(request, released);
        var grouped = new LinkedHashMap<String, List<FilterToolContracts.Condition>>();
        for (Filter filter : request.filters()) {
            FeatureType type = released.features().get(filter.feature()).type();
            var condition = new FilterToolContracts.Condition(
                    FilterToolContracts.Comparison.valueOf(filter.comparison().name()), type, filter.values());
            grouped.computeIfAbsent(filter.feature(), ignored -> new ArrayList<>()).add(condition);
        }
        var conditions = new LinkedHashMap<String, FilterToolContracts.FeatureFilter>();
        grouped.forEach((name, values) -> conditions.put(name, new FilterToolContracts.FeatureFilter(
                values, Collections.nCopies(values.size() - 1, FilterToolContracts.LogicalOperator.AND))));
        return new NodeToolContracts.FilterDatasets(node(request), List.of(new NodeToolContracts.DatasetFilter(
                request.fileName(), new FilterToolContracts.FilterDocument(
                FilterToolContracts.LogicalOperator.AND, conditions), Map.of())));
    }

    public Report report(Request request, JsonNode aggregate, List<Decision> decisions,
                         List<AgentContracts.MessageTrace> messages) {
        requireRequest(request);
        Released released = released(request, aggregate);
        var features = new ArrayList<Feature>();
        var omissions = new ArrayList<Omission>();
        var reportDecisions = new ArrayList<>(decisions);
        List<String> selected = request.variables();
        if (selected.isEmpty()) {
            var available = new TreeSet<>(released.features().keySet());
            available.addAll(released.omitted());
            selected = available.stream().limit(30).toList();
            if (available.size() > 30) reportDecisions.add(new Decision("scope", VARIABLES_LIMITED_TO_30));
        }
        for (String name : selected) {
            if (released.withheld() || released.omitted().contains(name)) {
                omissions.add(new Omission(name, SUPPRESSED));
                continue;
            }
            ReleasedFeature feature = released.features().get(name);
            if (feature == null) {
                omissions.add(new Omission(name, NOT_RELEASED));
                continue;
            }
            JsonNode stats = feature.stats();
            boolean numeric = feature.type() == FeatureType.CONTINUOUS;
            features.add(new Feature(name, feature.type(), count(stats),
                    numeric ? number(stats, "min") : null, numeric ? number(stats, "max") : null,
                    numeric ? number(stats, "mean") : null, numeric ? number(stats, "median") : null));
        }
        return new Report(request.projectId(), request.nodeId(), request.fileName(), !request.filters().isEmpty(),
                features, omissions, reportDecisions, messages);
    }

    private void validate(Request request, Released released) {
        for (String variable : request.variables()) {
            if (!released.features().containsKey(variable) && !released.omitted().contains(variable)) {
                throw new IllegalArgumentException("Selected variable is not in released metadata");
            }
        }
        for (Filter filter : request.filters()) {
            ReleasedFeature feature = released.features().get(filter.feature());
            if (released.withheld() || released.omitted().contains(filter.feature()) || feature == null) {
                throw new IllegalArgumentException("Filter feature is not released");
            }
            validateValues(filter, feature.type());
        }
    }

    private void validateValues(Filter filter, FeatureType type) {
        if (type == FeatureType.CATEGORICAL) {
            if (filter.comparison() != Comparison.EQUAL) {
                throw new IllegalArgumentException("Categorical filters support equal only");
            }
            return;
        }
        if (type == FeatureType.CONTINUOUS) {
            List<BigDecimal> values = filter.values().stream().map(DatasetSummaryPolicy::decimal).toList();
            if (values.size() == 2 && values.get(0).compareTo(values.get(1)) > 0) {
                throw new IllegalArgumentException("Numeric range endpoints must be ordered");
            }
        } else {
            List<LocalDate> values = filter.values().stream().map(DatasetSummaryPolicy::date).toList();
            if (values.size() == 2 && values.get(0).isAfter(values.get(1))) {
                throw new IllegalArgumentException("Date range endpoints must be ordered");
            }
        }
    }

    private static BigDecimal decimal(String value) {
        if (!value.matches("[+-]?(?:[0-9]+(?:\\.[0-9]+)?|\\.[0-9]+)")) {
            throw new IllegalArgumentException("A plain decimal value is required");
        }
        BigDecimal number = new BigDecimal(value);
        double wire = number.doubleValue();
        if (!Double.isFinite(wire) || (wire == 0 && number.signum() != 0)) {
            throw new IllegalArgumentException("Numeric value is outside supported bounds");
        }
        return number;
    }

    private static LocalDate date(String value) {
        if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
            throw new IllegalArgumentException("An ISO calendar date is required");
        }
        try {
            LocalDate parsed = LocalDate.parse(value);
            if (parsed.getYear() < 1) throw new IllegalArgumentException("Invalid calendar date");
            return parsed;
        } catch (DateTimeParseException ignored) {
            throw new IllegalArgumentException("Invalid calendar date");
        }
    }

    private Released released(Request request, JsonNode data) {
        // Never select, merge, or pool results from a multi-file response.
        if (data == null || !data.isArray() || data.size() != 1 || !data.get(0).isObject()) {
            throw new IllegalArgumentException("Exactly one aggregate dataset is required");
        }
        JsonNode profile = data.get(0);
        if (!profile.path("fileName").isTextual()
                || !request.fileName().equals(profile.path("fileName").textValue())) {
            throw new IllegalArgumentException("Aggregate dataset does not match request");
        }
        JsonNode version = profile.path("disclosurePolicyVersion");
        JsonNode mode = profile.path("disclosureMode");
        if (!version.isIntegralNumber() || !version.canConvertToInt() || !mode.isTextual()
                || !(version.intValue() == 4 && mode.textValue().equals("WHOLE_DATASET")
                || version.intValue() == 2 && mode.textValue().equals("COHORT_AGGREGATES"))) {
            throw new IllegalArgumentException("Unsupported disclosure policy");
        }
        if (profile.has("disclosureWithheld") && !profile.get("disclosureWithheld").isBoolean()) {
            throw new IllegalArgumentException("Invalid disclosure metadata");
        }
        var features = new HashMap<String, ReleasedFeature>();
        readFeatures(profile, "continuousFeatures", FeatureType.CONTINUOUS, features);
        readFeatures(profile, "categoricalFeatures", FeatureType.CATEGORICAL, features);
        readFeatures(profile, "dateFeatures", FeatureType.DATE, features);
        var omitted = new HashSet<String>();
        for (JsonNode item : array(profile, "omittedFeatures")) {
            if (!omitted.add(featureName(item))) {
                throw new IllegalArgumentException("Duplicate omitted feature metadata");
            }
        }
        // Omission wins even if a contradictory payload also includes released statistics.
        features.forEach((name, feature) -> {
            if (feature.stats().path("suppressed").asBoolean(false)
                    || feature.stats().path("disclosureWithheld").asBoolean(false)) omitted.add(name);
        });
        return new Released(features, omitted, profile.path("disclosureWithheld").asBoolean(false));
    }

    private void readFeatures(JsonNode profile, String field, FeatureType type,
                              Map<String, ReleasedFeature> features) {
        for (JsonNode item : array(profile, field)) {
            if (features.putIfAbsent(featureName(item), new ReleasedFeature(type, item)) != null) {
                throw new IllegalArgumentException("Ambiguous released feature metadata");
            }
        }
    }

    private static Iterable<JsonNode> array(JsonNode profile, String field) {
        JsonNode items = profile.get(field);
        if (items == null || items.isNull()) return List.of();
        if (!items.isArray()) throw new IllegalArgumentException("Invalid feature metadata");
        return items;
    }

    private static String featureName(JsonNode item) {
        JsonNode name = item.path("featureName");
        if (!item.isObject() || !name.isTextual() || name.textValue().isBlank()) {
            throw new IllegalArgumentException("Invalid feature metadata");
        }
        return name.textValue();
    }

    private static Long count(JsonNode stats) {
        JsonNode count = stats.path("count");
        if (stats.has("countsReleased") && !stats.path("countsReleased").asBoolean(false)) return null;
        return count.isIntegralNumber() && count.canConvertToLong() && count.longValue() >= 0
                ? count.longValue() : null;
    }

    private static Double number(JsonNode stats, String field) {
        JsonNode value = stats.path(field);
        return value.isNumber() && Double.isFinite(value.doubleValue()) ? value.doubleValue() : null;
    }

    private static NodeToolContracts.Node node(Request request) {
        return new NodeToolContracts.Node(request.nodeId(), request.projectId());
    }

    private static void requireRequest(Request request) {
        if (request == null) throw new IllegalArgumentException("Summary request is required");
    }

    private record ReleasedFeature(FeatureType type, JsonNode stats) { }
    private record Released(Map<String, ReleasedFeature> features, Set<String> omitted, boolean withheld) { }
}
