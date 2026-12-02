package org.taniwha.agents.platform;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.taniwha.service.*;
import org.taniwha.tools.*;
import org.taniwha.tools.dto.NodeToolContracts.Cleaning;
import org.taniwha.tools.state.ToolInvocationStore;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.taniwha.agents.platform.PlatformContracts.*;

class AgentToolBridgeTest {
    private final ObjectMapper json = new ObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    private final UserService users = mock(UserService.class);
    private final ProjectService projects = mock(ProjectService.class);
    private final SchemaService schemas = mock(SchemaService.class);
    private final ToolAccess access = new ToolAccess(users, projects);
    private final ToolAvailability availability = mock(ToolAvailability.class);
    private final ToolInvocationStore store = mock(ToolInvocationStore.class);
    private final LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
    private final Scope project = new Scope(ScopeKind.PROJECT, "p1");
    private final Scope global = new Scope(ScopeKind.GLOBAL, null);
    private final ToolCallContext user = context("alice", "ROLE_USER");
    private final ToolCallContext admin = context("admin", "ROLE_ADMIN");
    private AnnotationConfigApplicationContext runtime;

    @AfterEach
    void close() {
        if (runtime != null) runtime.close();
        validator.close();
    }

    private AgentToolBridge bridge() {
        when(availability.enabled(any())).thenReturn(true);
        when(users.userHasAccessToNode(anyString(), anyString())).thenReturn(true);
        when(projects.getProjectNodeIds("p1")).thenReturn(List.of("n1", "n2"));
        validator.afterPropertiesSet();
        runtime = new AnnotationConfigApplicationContext();
        runtime.registerBean(ToolAccess.class, () -> access);
        runtime.registerBean(ObjectMapper.class, () -> json);
        runtime.registerBean(ToolAvailability.class, () -> availability);
        runtime.registerBean(jakarta.validation.Validator.class, () -> validator);
        runtime.registerBean(ToolInvocationStore.class, () -> store);
        runtime.registerBean(WorkspaceTools.class, () -> new WorkspaceTools(access, schemas, projects, mock(RDFService.class)));
        runtime.registerBean(NodeMetadataTools.class, () -> mock(NodeMetadataTools.class));
        runtime.registerBean(NodeDatasetTools.class, () -> mock(NodeDatasetTools.class));
        runtime.registerBean(MappingTools.class, () -> mock(MappingTools.class));
        runtime.registerBean(DiscoveryTools.class, () -> mock(DiscoveryTools.class));
        runtime.registerBean(ProvenanceTools.class, () -> mock(ProvenanceTools.class));
        runtime.registerBean(SecurePoolingTools.class, () -> mock(SecurePoolingTools.class));
        runtime.registerBean(FhirTools.class, () -> mock(FhirTools.class));
        runtime.register(ToolInvocationGuard.class, ToolProxyConfiguration.class);
        runtime.refresh();
        var providers = List.copyOf(runtime.getBeansOfType(ToolProvider.class).values());
        var catalog = new ToolCatalog(providers, availability);
        return new AgentToolBridge(catalog, providers, new SpecialistRolePolicy(catalog), json, validator, access, projects);
    }

    @Test
    void metadataAndNormalizationDoNotExecuteAndVoidIsCanonicalEmptyObject() throws Exception {
        var bridge = bridge();
        var step = step("schema.get", "null");
        assertThat(bridge.describe(step).inputType()).isEqualTo(Void.class);
        assertThat(bridge.approvalInput(step)).isNull();
        assertThat(bridge.normalize(step).input()).isEqualTo(json.createObjectNode());
        assertThat(bridge.approvalInput(step("schema.get", "{}"))).isNull();
        assertThatThrownBy(() -> bridge.describe(step("schema.get", "{\"userToken\":\"secret\"}")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> bridge.describe(new Step("schema.get", 2, json.createObjectNode())))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> bridge.describe(step("users.list", "{}"))).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(schemas, store);
    }

    @Test
    void strictConversionRejectsUnknownNestedCredentialsAndInvalidBeanConstraints() throws Exception {
        var bridge = bridge();
        for (String credential : List.of("userToken", "kerberosTgt", "authentication", "password", "unknown")) {
            var input = json.readTree("{\"node\":{\"nodeId\":\"n1\",\"projectId\":\"p1\"},\"category\":\"DATASETS\",\"name\":\"a.csv\",\"options\":{}}");
            ((com.fasterxml.jackson.databind.node.ObjectNode) input.path("options")).put(credential, "secret");
            assertThatThrownBy(() -> bridge.normalize(new Step("cleaning.start", 1, input)))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining("secret");
        }
        assertThatThrownBy(() -> bridge.normalize(step("cleaning.start", """
                {"node":{"nodeId":"n1","projectId":"p1"},"category":"DATASETS","name":"a.csv","options":{"decimalPlaces":99}}
                """))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> bridge.normalize(step("cleaning.start", """
                {"node":{"nodeId":"n1","projectId":"p1"},"category":"DATASETS","name":"a.csv","options":{"removeDuplicates":"true"}}
                """))).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(store, schemas);
    }

    @Test
    void approvalsUseTheSameTypedDefaultsAsTheGuardAndPreflightNeedsNoGrant() throws Exception {
        var bridge = bridge();
        var step = step("cleaning.start", """
                {"node":{"nodeId":"n1","projectId":"p1"},"category":"DATASETS","name":"a.csv","options":{}}
                """);
        bridge.preflight(user, project, step);
        Object typed = bridge.approvalInput(step);
        assertThat(typed).isInstanceOf(Cleaning.class);
        var normalized = bridge.normalize(step);
        assertThat(normalized.input().path("options").path("dateOutputFormat").asText()).isEqualTo("YYYY-MM-DD");
        var approved = user.withApproval(step.tool(), step.version(), typed, Duration.ofMinutes(1));
        approved.requireApproval(step.tool(), step.version(), bridge.approvalInput(normalized));
        assertThatThrownBy(() -> approved.requireApproval(step.tool(), step.version(), step.input()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> bridge.invoke(Role.DATA_PREPARATION, user, project, step)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(store);
    }

    @Test
    void invokesActualCglibGuardWithExactGrantAndReplaysWithoutRepeatingWrite() throws Exception {
        var bridge = bridge();
        assertThat(org.springframework.aop.support.AopUtils.isCglibProxy(runtime.getBean(WorkspaceTools.class))).isTrue();
        var step = step("schema.remove", "{}");
        bridge.preflight(admin, global, step);
        assertThatThrownBy(() -> bridge.invoke(Role.ADMINISTRATION, admin, global, step)).isInstanceOf(AccessDeniedException.class);
        var approved = admin.withApproval(step.tool(), 1, bridge.approvalInput(step), Duration.ofMinutes(1));
        var claims = new java.util.concurrent.atomic.AtomicInteger();
        when(store.claim(eq("admin"), eq("schema.remove"), eq(approved.invocationId()), anyString())).thenAnswer(call -> {
            boolean acquired = claims.incrementAndGet() == 1;
            var entry = new ToolInvocationStore.Entry("key", call.getArgument(3),
                    acquired ? ToolInvocationStore.State.RUNNING : ToolInvocationStore.State.SUCCEEDED,
                    acquired ? null : "{\"completed\":true,\"message\":\"Global schema removed\"}", null, Instant.now());
            return new ToolInvocationStore.Claim(acquired, entry);
        });
        assertThat(bridge.invoke(Role.ADMINISTRATION, approved, global, step).path("completed").asBoolean()).isTrue();
        assertThat(bridge.invoke(Role.ADMINISTRATION, approved, global, step).path("completed").asBoolean()).isTrue();
        verify(schemas, times(1)).removeSchema();
        verify(store, times(2)).claim(eq("admin"), eq("schema.remove"), eq(approved.invocationId()), anyString());
        verify(store).complete(eq("key"), anyString());
        assertThatThrownBy(() -> bridge.invoke(Role.DISCOVERY, approved, global, step)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> bridge.invoke(Role.ADMINISTRATION, approved, project, step)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void enforcesProjectReferencesAndCurrentAccessForReads() throws Exception {
        var bridge = bridge();
        var health = step("nodes.health", "{\"nodeId\":\"n1\",\"projectId\":\"p1\"}");
        bridge.preflight(user, project, health);
        for (String projectId : List.of("null", "\"p2\"")) {
            assertThatThrownBy(() -> bridge.preflight(user, project,
                    step("nodes.health", "{\"nodeId\":\"n1\",\"projectId\":" + projectId + "}")))
                    .isInstanceOf(AccessDeniedException.class);
        }
        when(users.userHasAccessToNode("alice", "n1")).thenReturn(false);
        assertThatThrownBy(() -> bridge.preflight(user, project, health)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> bridge.invoke(Role.DISCOVERY, user, project, health)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> bridge.preflight(user, project, step("nodes.list", "{}"))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> bridge.preflight(user, project, step("provenance.export", "{\"projectId\":\"p2\"}")))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void nestedHarmonizationSourcesAndBindingsCannotEscapeTheProject() throws Exception {
        var bridge=bridge();
        var document=json.readTree("""
                {"node":{"nodeId":"n1","projectId":"p1"},"fileMappings":{"elements.csv":["a.csv"]},
                 "mappingSpec":{"specVersion":"2.0.0","ruleLanguage":"json-logic","targetSchema":{"type":"object"},
                  "sources":[{"sourceId":"s","nodeId":"n1","fileName":"elements.csv"}],"datasetBindings":[],
                  "mappings":[{"id":"m","targetField":"x","mappingType":"standard","inputs":[],
                    "rules":[{"id":"r","logic":{"==":[1,1]},"then":{"kind":"constant","value":"1"}}]}]}}
                """);
        bridge.preflight(user,project,new Step("harmonization.start",1,document));
        ((com.fasterxml.jackson.databind.node.ObjectNode) document.at("/mappingSpec/sources/0")).put("nodeId","outside");
        assertThatThrownBy(()->bridge.preflight(user,project,new Step("harmonization.start",1,document)))
                .isInstanceOf(AccessDeniedException.class);
        ((com.fasterxml.jackson.databind.node.ObjectNode) document.at("/mappingSpec/sources/0")).put("nodeId","n1");
        ((com.fasterxml.jackson.databind.node.ObjectNode) document.path("mappingSpec")).putArray("datasetBindings")
                .addObject().put("sourceId","s").put("nodeId","outside").put("elementFileName","elements.csv")
                .putArray("datasets").add("a.csv");
        assertThatThrownBy(()->bridge.preflight(user,project,new Step("harmonization.start",1,document)))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(store);
    }

    @Test
    void mappingColumnsRequireExplicitProjectAccessibleNodesIncludingAnchor() throws Exception {
        var bridge = bridge();
        bridge.preflight(user, project, step("mappings.suggest", "{\"elementFiles\":[{\"nodeId\":\"n1\",\"column\":\"age\"}]}"));
        assertThatThrownBy(() -> bridge.preflight(user, project,
                step("mappings.suggest", "{\"elementFiles\":[{\"column\":\"age\"}]}"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> bridge.preflight(user, project,
                step("columns.rank_similar", "{\"anchor\":{\"nodeId\":\"n3\",\"column\":\"age\"},\"candidates\":[]}")))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> bridge.preflight(user, project,
                step("columns.rank_similar", "{\"anchor\":{\"nodeId\":\"n1\",\"column\":\"age\"},\"candidates\":[{\"nodeId\":\"n3\",\"column\":\"age\"}]}")))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void nodeLocalAdministrationDoesNotAutomaticallyRequireAdminButGlobalDoes() throws Exception {
        var bridge = bridge();
        bridge.preflight(user, project, step("nodes.fdp_publish", "{\"nodeId\":\"n1\",\"projectId\":\"p1\"}"));
        assertThatThrownBy(() -> bridge.preflight(user, global, step("schema.get", "{}"))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> bridge.preflight(user, project,
                step("provenance.list_activity", "{\"projectId\":\"p1\",\"page\":0,\"size\":10}"))).isInstanceOf(AccessDeniedException.class);
        bridge.preflight(admin, project, step("provenance.list_activity", "{\"projectId\":\"p1\",\"page\":0,\"size\":10}"));
    }

    @Test
    void allParticipantsAreCheckedInMultiNodeScope() throws Exception {
        var bridge = bridge();
        var step = step("datasets.secure_pool", """
                {"sources":[{"node":{"nodeId":"n1","projectId":"p1"},"fileName":"a.csv"},
                            {"node":{"nodeId":"n2","projectId":"p1"},"fileName":"b.csv"}],
                 "features":[{"id":"age","type":"continuous","members":[
                    {"nodeId":"n1","fileName":"a.csv","column":"age"},
                    {"nodeId":"n2","fileName":"b.csv","column":"age"}]}]}
                """);
        bridge.preflight(user, project, step);
        when(users.userHasAccessToNode("alice", "n2")).thenReturn(false);
        assertThatThrownBy(() -> bridge.preflight(user, project, step)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void enforcesCapabilitiesAndResultByteLimit() throws Exception {
        var bridge = bridge();
        when(schemas.getSchema()).thenReturn("x".repeat(MAX_RESULT_BYTES));
        assertThatThrownBy(() -> bridge.invoke(Role.MAPPING, user, project, step("schema.get", "{}")))
                .isInstanceOfSatisfying(ToolException.class, failure -> {
                    assertThat(failure.error().code()).isEqualTo(ToolError.Code.RESULT_UNAVAILABLE);
                    assertThat(failure.error().outcome()).isEqualTo(ToolError.Outcome.COMPLETED);
                });
        when(availability.enabled(ToolOperation.Capability.FHIR)).thenReturn(false);
        var providers = List.copyOf(runtime.getBeansOfType(ToolProvider.class).values());
        var catalog = new ToolCatalog(providers, availability);
        var disabled = new AgentToolBridge(catalog, providers, new SpecialistRolePolicy(catalog), json, validator, access, projects);
        var step = step("fhir.example_clusters", "{}");
        assertThat(disabled.describe(step).enabled()).isFalse();
        assertThatThrownBy(() -> disabled.preflight(user, project, step))
                .isInstanceOfSatisfying(ToolException.class, failure -> assertThat(failure.error().code()).isEqualTo(ToolError.Code.CAPABILITY_DISABLED));
    }

    private Step step(String name, String input) throws Exception { return new Step(name, 1, json.readTree(input)); }

    private static ToolCallContext context(String name, String authority) {
        return new ToolCallContext(UsernamePasswordAuthenticationToken.authenticated(name, null,
                AuthorityUtils.createAuthorityList(authority)), null, null, Set.of());
    }
}
