package org.taniwha.tools;

import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.taniwha.model.ProjectProvenanceRecord;
import org.taniwha.service.ProjectProvenanceService;
import org.taniwha.tools.dto.ProvenanceToolContracts.*;


@Component
public class ProvenanceTools implements ToolProvider {
    private final ProjectProvenanceService provenance;
    private final ToolAccess access;

    public ProvenanceTools(ProjectProvenanceService provenance, ToolAccess access) {
        this.provenance = provenance;
        this.access = access;
    }

    @ToolOperation(name = "provenance.list_activity", description = "Read a bounded page of project activity records; administrator access is required.", permission = ToolOperation.Permission.ADMIN)
    public ActivityPage listActivity(Authentication caller, ActivityQuery query) {
        access.requireAdmin(caller);
        Assert.notNull(query, "Activity query is required");
        var page = provenance.listActivity(query.projectId(), query.page(), query.size(), caller);
        return new ActivityPage(page.getContent(), page.getNumber(), page.getSize(),
                page.getTotalElements(), page.getTotalPages());
    }

    @ToolOperation(name = "provenance.get_activity", description = "Read a project-scoped activity record; administrator access is required.", permission = ToolOperation.Permission.ADMIN)
    public ProjectProvenanceRecord getActivity(Authentication caller, EventQuery query) {
        access.requireAdmin(caller);
        Assert.notNull(query, "Event query is required");
        return provenance.getActivity(query.projectId(), query.eventId(), caller);
    }

    @ToolOperation(name = "provenance.export", description = "Export PROV-O JSON-LD using the application's existing project-access policy.", permission = ToolOperation.Permission.PROJECT_ACCESS)
    public ProvDocument export(Authentication caller, ProjectQuery query) {
        access.requireUser(caller);
        Assert.notNull(query, "Project query is required");
        return new ProvDocument(provenance.exportProvO(query.projectId(), caller));
    }
}
