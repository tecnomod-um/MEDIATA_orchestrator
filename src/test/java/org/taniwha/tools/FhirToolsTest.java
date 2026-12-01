package org.taniwha.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.taniwha.dto.SystemCapabilitiesDTO;
import org.taniwha.service.FHIRService;
import org.taniwha.service.ProjectService;
import org.taniwha.service.SystemService;
import org.taniwha.service.UserService;
import org.taniwha.tools.dto.FhirToolContracts.*;

import java.io.IOException;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class FhirToolsTest {
    private final Authentication user = UsernamePasswordAuthenticationToken.authenticated(
            "alice", null, AuthorityUtils.createAuthorityList("ROLE_USER"));
    private final FHIRService fhir = mock(FHIRService.class);
    private final SystemService system = mock(SystemService.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final ToolAccess access = new ToolAccess(mock(UserService.class), mock(ProjectService.class));
    private final FhirTools tools = new FhirTools(fhir, system, access, mapper);

    @Test
    void disabledCapabilityRejectsBeforeReadingFixture() {
        when(system.getCapabilities()).thenReturn(new SystemCapabilitiesDTO(true, false));
        assertThatThrownBy(() -> tools.exampleClusters(user, new ExampleClustersQuery()))
                .isInstanceOfSatisfying(ToolException.class, failure -> {
                    assertThat(failure.error().code()).isEqualTo(ToolError.Code.CAPABILITY_DISABLED);
                    assertThat(failure.error().retry()).isEqualTo(ToolError.Retry.NEVER);
                    assertThat(failure.error().outcome()).isEqualTo(ToolError.Outcome.NOT_STARTED);
                });
        verifyNoInteractions(fhir);
    }

    @Test
    void authenticationAndInputAreRequired() {
        assertThatThrownBy(() -> tools.exampleClusters(null, new ExampleClustersQuery()))
                .isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        assertThatThrownBy(() -> tools.exampleClusters(user, null)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(system, fhir);
    }

    @Test
    void enabledCapabilityReturnsOnlyExplicitlyLabeledExampleData() throws Exception {
        when(system.getCapabilities()).thenReturn(new SystemCapabilitiesDTO(false, true));
        var fixture = new FHIRService().processClusters("ignored");
        when(fhir.processClusters("{}")).thenReturn(fixture);
        var query = mapper.readValue("{}", ExampleClustersQuery.class);
        var result = tools.exampleClusters(user, query);
        assertThat(result.isExample()).isTrue();
        assertThat(mapper.valueToTree(result).path("isExample").asBoolean()).isTrue();
        assertThat(result.kind()).isEqualTo(ResultKind.EXAMPLE_FIXTURE);
        assertThat(result.source()).isEqualTo("static/only_clusters_resQ_sk.json");
        assertThat(result.limitation()).contains("not generated", "not FHIR resources", "does not invoke");
        assertThat(mapper.<com.fasterxml.jackson.databind.JsonNode>valueToTree(result.clusters()))
                .isEqualTo(mapper.readTree(fixture));
        assertThatThrownBy(() -> result.clusters().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> result.clusters().values().iterator().next().clear())
                .isInstanceOf(UnsupportedOperationException.class);
        verify(fhir).processClusters("{}");
    }

    @Test
    void unreadableFixtureDoesNotProduceFabricatedResults() throws Exception {
        when(system.getCapabilities()).thenReturn(new SystemCapabilitiesDTO(false, true));
        when(fhir.processClusters("{}")).thenThrow(new IOException("missing fixture"));
        assertThatThrownBy(() -> tools.exampleClusters(user, new ExampleClustersQuery()))
                .isInstanceOfSatisfying(ToolException.class, failure -> {
                    assertThat(failure.error().code()).isEqualTo(ToolError.Code.RESULT_UNAVAILABLE);
                    assertThat(failure.error().message()).doesNotContain("missing fixture");
                });
    }

    @Test
    void invalidFixturesReturnSafeErrorsWithoutPayloads() throws Exception {
        when(system.getCapabilities()).thenReturn(new SystemCapabilitiesDTO(false, true));
        for (String invalid : new String[] { "private malformed payload", "null", "[]", "{\"Cluster\":null}",
                "{\"Cluster\":{\"attribute\":42}}", "{} {}" }) {
            when(fhir.processClusters("{}")).thenReturn(invalid);
            assertThatThrownBy(() -> tools.exampleClusters(user, new ExampleClustersQuery()))
                    .isInstanceOfSatisfying(ToolException.class, failure -> {
                        assertThat(failure.error().code()).isEqualTo(ToolError.Code.INVALID_DEPENDENCY_RESPONSE);
                        assertThat(failure.error().message()).isEqualTo("The FHIR demonstration fixture has an invalid format");
                    });
        }
    }

    @Test
    void contractSchemasAreResolvableAndToolIsReadOnly() throws Exception {
        assertThat(ToolSchemas.schema(ExampleClustersQuery.class)).isNotNull();
        assertThat(ToolSchemas.schema(ExampleClustersResult.class).toString()).contains("EXAMPLE_FIXTURE", "limitation");
        var operation = FhirTools.class.getMethod("exampleClusters", Authentication.class, ExampleClustersQuery.class)
                .getAnnotation(ToolOperation.class);
        assertThat(operation.name()).isEqualTo("fhir.example_clusters");
        assertThat(operation.effect()).isEqualTo(ToolOperation.Effect.READ_ONLY);
        assertThat(operation.capability()).isEqualTo(ToolOperation.Capability.FHIR);
    }
}
