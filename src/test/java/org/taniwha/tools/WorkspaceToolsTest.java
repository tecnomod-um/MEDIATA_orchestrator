package org.taniwha.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.taniwha.dto.SaveProjectRequestDTO;
import org.taniwha.service.*;
import org.taniwha.tools.dto.WorkspaceToolContracts.SchemaDocument;

import java.util.Set;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkspaceToolsTest {
    private final Authentication admin = UsernamePasswordAuthenticationToken.authenticated("admin", null, AuthorityUtils.createAuthorityList("ROLE_ADMIN"));
    private final Authentication user = UsernamePasswordAuthenticationToken.authenticated("alice", null, AuthorityUtils.createAuthorityList("ROLE_USER"));
    private final ProjectService projects = mock(ProjectService.class);
    private final ToolAccess access = new ToolAccess(mock(UserService.class), projects);
    private final SchemaService schemas = new SchemaService(new ObjectMapper());
    private final WorkspaceTools tools = new WorkspaceTools(access, schemas, projects, mock(RDFService.class));

    @Test
    void schemaOperationsRetainTheExistingGlobalSemanticsButRequireAdminAndGrant() throws Exception {
        var schema = new SchemaDocument(new ObjectMapper().readTree("{\"type\":\"object\"}"));
        assertThatThrownBy(() -> tools.saveSchema(ToolCallContext.readOnly(admin), schema)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> tools.saveSchema(ToolCallContext.readOnly(user).withApproval("schema.save", schema, java.time.Duration.ofMinutes(1)), schema)).isInstanceOf(AccessDeniedException.class);
        var approved = ToolCallContext.readOnly(admin).withApproval("schema.save", schema, java.time.Duration.ofMinutes(1))
                .withApproval("schema.remove", null, java.time.Duration.ofMinutes(1));
        tools.saveSchema(approved, schema);
        assertThat(tools.schema(user)).contains("object");
        tools.removeSchema(approved);
        assertThat(tools.schema(user)).isNull();
    }

    @Test
    void projectSavingScopesAndRestoresProvenanceActorEvenWhenSavingFails() {
        var original = SecurityContextHolder.createEmptyContext(); original.setAuthentication(user);
        SecurityContextHolder.setContext(original);
        try {
            var request = new SaveProjectRequestDTO(); request.setName("Clinical project");
            when(projects.saveProject(request)).thenAnswer(invocation -> {
                assertThat(SecurityContextHolder.getContext().getAuthentication()).isSameAs(admin);
                throw new IllegalStateException("database unavailable");
            });
            var approved = ToolCallContext.readOnly(admin).withApproval("projects.save", request, java.time.Duration.ofMinutes(1));
            assertThatThrownBy(() -> tools.saveProject(approved, request)).isInstanceOf(IllegalStateException.class);
            assertThat(SecurityContextHolder.getContext()).isSameAs(original);
        } finally { SecurityContextHolder.clearContext(); }
    }
}
