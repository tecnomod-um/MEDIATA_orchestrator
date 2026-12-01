package org.taniwha.tools.dto;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;
import org.taniwha.tools.dto.NodeToolContracts.Node;
import java.util.*;

public final class SecurePoolingContracts {
    private SecurePoolingContracts() { }
    public enum FeatureType { continuous, categorical, date }

    public record Source(@Schema(requiredMode=Schema.RequiredMode.REQUIRED) Node node,
                         @Schema(requiredMode=Schema.RequiredMode.REQUIRED, maxLength=160) String fileName,
                         @jakarta.validation.Valid @Schema(description="Optional typed filter expression; omitted means the complete dataset") FilterToolContracts.FilterDocument filters) {
        public Source {
            Objects.requireNonNull(node, "Node is required");
            fileName = NodeToolContracts.fileName(fileName);
            if(fileName.length()>160 || !fileName.matches("(?i).+\\.(csv|xlsx)") || !node.nodeId().matches("[A-Za-z0-9._-]{1,80}"))
                throw new IllegalArgumentException("Secure pooling requires a bounded registered node ID and a CSV/XLSX dataset name");
        }
    }
    public record Member(@Schema(requiredMode=Schema.RequiredMode.REQUIRED) String nodeId,
                         @Schema(requiredMode=Schema.RequiredMode.REQUIRED) String fileName,
                         @Schema(requiredMode=Schema.RequiredMode.REQUIRED, maxLength=160) String column) {
        public Member {
            nodeId = NodeToolContracts.identifier(nodeId); fileName = NodeToolContracts.fileName(fileName);
            if (column == null || column.isBlank() || column.length()>160 || !column.equals(column.strip()) || column.chars().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException("A bounded column name is required");
        }
    }
    public record Feature(@Schema(requiredMode=Schema.RequiredMode.REQUIRED) String id,
                          @Schema(requiredMode=Schema.RequiredMode.REQUIRED) FeatureType type,
                          @jakarta.validation.Valid @jakarta.validation.constraints.Size(min=2,max=64) @Schema(requiredMode=Schema.RequiredMode.REQUIRED) List<Member> members) {
        public Feature {
            id = NodeToolContracts.identifier(id);
            if(id.length()>160) throw new IllegalArgumentException("A bounded feature ID is required");
            if (type == null || members == null || members.size()<2 || members.size()>64 || members.stream().anyMatch(Objects::isNull))
                throw new IllegalArgumentException("A feature requires a type and 2 to 64 members");
            members = List.copyOf(members);
            if (members.stream().map(Member::nodeId).distinct().count()<2
                    || members.stream().map(m->List.of(m.nodeId(),m.fileName())).distinct().count()!=members.size())
                throw new IllegalArgumentException("Feature members must use distinct sources across at least two nodes");
        }
    }
    public record Request(@jakarta.validation.Valid @jakarta.validation.constraints.Size(min=2,max=64) @Schema(requiredMode=Schema.RequiredMode.REQUIRED) List<Source> sources,
                          @jakarta.validation.Valid @jakarta.validation.constraints.Size(min=1,max=256) @Schema(requiredMode=Schema.RequiredMode.REQUIRED) List<Feature> features) implements NodeScope {
        public Request {
            if (sources == null || sources.size()<2 || sources.size()>64 || sources.stream().anyMatch(Objects::isNull)
                    || features == null || features.isEmpty() || features.size()>256 || features.stream().anyMatch(Objects::isNull))
                throw new IllegalArgumentException("Supply bounded sources and pooled features");
            sources = List.copyOf(sources); features = List.copyOf(features);
            var nodes = new HashMap<String, Node>(); var sourceKeys = new HashSet<List<String>>();
            for (var source : sources) {
                Node previous = nodes.putIfAbsent(source.node().nodeId(), source.node());
                if ((previous != null && !previous.equals(source.node()))
                        || !sourceKeys.add(List.of(source.node().nodeId(), source.fileName())))
                    throw new IllegalArgumentException("Sources require unique node/file pairs and consistent project scope");
            }
            if (nodes.size()<2 || nodes.size()>16 || features.stream().map(Feature::id).distinct().count()!=features.size())
                throw new IllegalArgumentException("Use 2 to 16 participants and unique feature IDs");
            var used = new HashSet<Member>(); var usedSources = new HashSet<List<String>>();
            for (var feature : features) for (var member : feature.members()) {
                var key = List.of(member.nodeId(), member.fileName());
                if (!sourceKeys.contains(key) || !used.add(member))
                    throw new IllegalArgumentException("Every member must reference a supplied source and occur in only one feature");
                usedSources.add(key);
            }
            if (!usedSources.equals(sourceKeys)) throw new IllegalArgumentException("Every source must contribute to a feature");
        }
        public List<Node> scopedNodes() { return sources.stream().map(Source::node).distinct().sorted(Comparator.comparing(Node::nodeId)).toList(); }
    }

    public record Domain(List<Double> boundaries, List<String> categories, List<Double> values, FeatureType type,
                         Boolean missingAllowed, Boolean unlistedCategoriesAllowed) { }
    public record Histogram(Domain domain, List<Long> counts, Double noiseVariance, List<Double> noiseComponents) { }
    public record Result(String protocol, String manifestHash, Map<String, Histogram> features, double rowEpsilon,
                         List<String> participants, Map<String, String> unavailable) { }
}
