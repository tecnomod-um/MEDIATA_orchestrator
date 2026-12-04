package org.taniwha.tools;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.taniwha.dto.ProjectDTO;
import org.taniwha.dto.SaveProjectRequestDTO;
import org.taniwha.dto.SemanticIntegrationResponseDTO;
import org.taniwha.service.ProjectService;
import org.taniwha.service.RDFService;
import org.taniwha.service.SchemaService;
import org.taniwha.tools.dto.NodeToolContracts.OperationResult;
import org.taniwha.tools.dto.WorkspaceToolContracts.*;

@Component
public class WorkspaceTools implements ToolProvider {
    private final ToolAccess access;
    private final SchemaService schemas;
    private final ProjectService projects;
    private final RDFService rdf;

    public WorkspaceTools(ToolAccess access, SchemaService schemas, ProjectService projects, RDFService rdf) {
        this.access = access; this.schemas = schemas; this.projects = projects; this.rdf = rdf;
    }

    @ToolOperation(name = "schema.get", description = "Read the existing global in-memory common schema. It is not a project-scoped or persistent schema.")
    @org.springframework.lang.Nullable
    public String schema(Authentication caller) { access.requireUser(caller); return schemas.getSchema(); }

    @ToolOperation(name = "schema.save", description = "Replace the global in-memory schema; administrator and explicit host approval required.", effect = ToolOperation.Effect.WRITE, permission = ToolOperation.Permission.ADMIN)
    public OperationResult saveSchema(ToolCallContext context, SchemaDocument request) throws Exception {
        requireAdminGrant(context, "schema.save", request); Assert.notNull(request, "Schema is required");
        schemas.saveSchema(request.schema()); return new OperationResult(true, "Global schema saved");
    }

    @ToolOperation(name = "schema.remove", description = "Remove the global in-memory schema; administrator and explicit host approval required.", effect = ToolOperation.Effect.WRITE, permission = ToolOperation.Permission.ADMIN)
    public OperationResult removeSchema(ToolCallContext context) {
        requireAdminGrant(context, "schema.remove", null); schemas.removeSchema(); return new OperationResult(true, "Global schema removed");
    }

    @ToolOperation(name = "projects.save", description = "Create or replace a complete project definition, including memberships and image; this is not a patch. Administrator and host approval required.", effect = ToolOperation.Effect.WRITE, permission = ToolOperation.Permission.ADMIN)
    public ProjectDTO saveProject(ToolCallContext context, SaveProjectRequestDTO request) {
        requireAdminGrant(context, "projects.save", request); Assert.notNull(request, "Project is required");
        Assert.hasText(request.getName(), "Project name is required");
        // Existing membership provenance obtains its actor from the Spring security context.
        var previous = SecurityContextHolder.getContext();
        var scoped = SecurityContextHolder.createEmptyContext(); scoped.setAuthentication(context.authentication());
        try { SecurityContextHolder.setContext(scoped); return projects.saveProject(request); }
        finally { SecurityContextHolder.setContext(previous); }
    }

    @ToolOperation(name = "rdf.generate", description = "Generate RDF from an explicit semantic mapping CSV using the configured RDF-builder; requires host approval.", effect = ToolOperation.Effect.START_PROCESSING, capability = ToolOperation.Capability.RDF_BUILDER)
    public SemanticIntegrationResponseDTO generateRdf(ToolCallContext context, MappingDocument request) {
        Assert.notNull(context, "Caller is required"); access.requireUser(context.authentication());
        context.requireApproval("rdf.generate", request); Assert.notNull(request, "Mapping CSV is required");
        return rdf.integrateMappings(request.csv());
    }

    private void requireAdminGrant(ToolCallContext context, String operation, Object input) {
        Assert.notNull(context, "Caller is required"); access.requireAdmin(context.authentication()); context.requireApproval(operation, input);
    }
}
