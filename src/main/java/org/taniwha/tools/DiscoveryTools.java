package org.taniwha.tools;

import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.taniwha.dto.SystemCapabilitiesDTO;
import org.taniwha.service.NodeAccessService;
import org.taniwha.service.NodeService;
import org.taniwha.service.ProjectService;
import org.taniwha.service.SystemService;
import org.taniwha.tools.dto.DiscoveryToolContracts.*;

import java.util.List;

@Component
public class DiscoveryTools implements ToolProvider {
    private final SystemService system;
    private final ProjectService projects;
    private final NodeService nodes;
    private final NodeAccessService nodeAccess;
    private final ToolAccess access;

    public DiscoveryTools(SystemService system, ProjectService projects, NodeService nodes,
                          NodeAccessService nodeAccess, ToolAccess access) {
        this.system = system;
        this.projects = projects;
        this.nodes = nodes;
        this.nodeAccess = nodeAccess;
        this.access = access;
    }

    @ToolOperation(name = "system.capabilities", description = "Read configured optional capabilities; these flags do not verify service health.")
    public SystemCapabilitiesDTO capabilities(Authentication caller) {
        access.requireUser(caller);
        return system.getCapabilities();
    }

    @ToolOperation(name = "projects.list", description = "List project names and descriptions for projects containing an accessible node; administrators may list all projects.", permission = ToolOperation.Permission.PROJECT_ACCESS)
    public List<ProjectSummary> projects(Authentication caller) {
        access.requireUser(caller);
        boolean admin = access.isAdmin(caller);
        return projects.listProjectSummaries().stream()
                .filter(p -> admin || p.nodeIds().stream().anyMatch(id -> access.canAccessNode(caller, id)))
                .map(p -> new ProjectSummary(p.id(), p.name(), p.description()))
                .toList();
    }

    @ToolOperation(name = "nodes.list", description = "List active registrations accessible to the caller, optionally within one project. Active registration is not a live health check; updates last-list-access time.", permission = ToolOperation.Permission.NODE_ACCESS)
    public List<NodeRegistration> nodes(Authentication caller, NodeQuery query) {
        access.requireUser(caller);
        Assert.notNull(query, "Node query is required");
        List<String> projectNodes = query.projectId() == null ? null : projects.getProjectNodeIds(query.projectId());
        return nodes.getNodeSummaries().stream()
                .filter(n -> projectNodes == null || projectNodes.contains(n.getNodeId()))
                .filter(n -> access.canAccessNode(caller, n.getNodeId()))
                .map(n -> new NodeRegistration(n.getNodeId(), n.getName(), n.getDescription()))
                .toList();
    }

    public MetadataResult metadata(Authentication caller, NodeMetadataQuery query) {
        access.requireUser(caller);
        Assert.notNull(query, "Metadata query is required");
        access.requireProjectNode(caller, query.projectId(), query.nodeId());
        var metadata = nodeAccess.getMetadata(query.nodeId());
        return new MetadataResult(metadata, metadata == null
                ? MetadataState.MISSING_OR_UNAVAILABLE : MetadataState.AVAILABLE);
    }
}
