package org.taniwha.tools.dto;

import org.taniwha.model.NodeMetadata;

public final class DiscoveryToolContracts {
    private DiscoveryToolContracts() { }

    public record NodeQuery(String projectId) {
        public NodeQuery {
            projectId = projectId == null || projectId.isBlank() ? null : projectId.trim();
        }
    }

    public record NodeMetadataQuery(String nodeId, String projectId) {
        public NodeMetadataQuery {
            if (nodeId == null || nodeId.isBlank()) throw new IllegalArgumentException("Node ID is required");
            nodeId = nodeId.trim();
            projectId = projectId == null || projectId.isBlank() ? null : projectId.trim();
        }
    }

    public record ProjectSummary(String id, String name, String description) { }

    public record NodeRegistration(String nodeId, String name, String description) { }

    // The existing client cannot distinguish missing metadata from a failed node request.
    public record MetadataResult(NodeMetadata metadata, MetadataState state) { }
    public enum MetadataState { AVAILABLE, MISSING_OR_UNAVAILABLE }
}
