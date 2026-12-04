package org.taniwha.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.taniwha.dto.*;
import org.taniwha.model.NodeMetadata;
import org.taniwha.model.NodeSummary;
import org.taniwha.model.ProjectProvenanceRecord;
import org.taniwha.service.*;
import org.taniwha.service.mapping.MappingService;
import org.taniwha.service.mapping.SimilarColumnsService;
import org.taniwha.tools.dto.DiscoveryToolContracts.*;
import org.taniwha.tools.dto.ProvenanceToolContracts.*;
import org.taniwha.tools.dto.TerminologyToolRequests.*;

import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ToolSuiteTest {
    private final UserService users = mock(UserService.class);
    private final ProjectService projects = mock(ProjectService.class);
    private final NodeService nodes = mock(NodeService.class);
    private final NodeAccessService nodeAccess = mock(NodeAccessService.class);
    private final SystemService system = mock(SystemService.class);
    private final MappingService mapping = mock(MappingService.class);
    private final SimilarColumnsService similar = mock(SimilarColumnsService.class);
    private final SemanticCdeScoringService scoring = mock(SemanticCdeScoringService.class);
    private final RDFService rdf = mock(RDFService.class);
    private final ProjectProvenanceService provenance = mock(ProjectProvenanceService.class);
    private final ObjectMapper json = new ObjectMapper();
    private final Authentication caller = UsernamePasswordAuthenticationToken.authenticated(
            "alice", null, AuthorityUtils.createAuthorityList("ROLE_USER"));
    private final Authentication admin = UsernamePasswordAuthenticationToken.authenticated(
            "admin", null, AuthorityUtils.createAuthorityList("ROLE_ADMIN"));
    private ToolAccess access;
    private MappingTools mappings;
    private DiscoveryTools discovery;
    private TerminologyTools terminology;
    private ProvenanceTools journal;
    private List<ToolProvider> providers;

    @BeforeEach
    void setUp() {
        when(system.getCapabilities()).thenReturn(new SystemCapabilitiesDTO(true,true));
        access = new ToolAccess(users, projects);
        mappings = new MappingTools(mapping, similar, scoring, access, json);
        discovery = new DiscoveryTools(system, projects, nodes, nodeAccess, access);
        terminology = new TerminologyTools(rdf, access, system);
        journal = new ProvenanceTools(provenance, access);
        providers = List.of(mappings, discovery, terminology, journal);
    }

    @TestFactory
    Stream<DynamicTest> everyToolRejectsMissingAnonymousAndUnauthenticatedCallers() {
        return providers.stream().flatMap(provider -> Arrays.stream(provider.getClass().getMethods())
                .filter(method -> method.isAnnotationPresent(ToolOperation.class))
                .flatMap(method -> Stream.of("missing", "anonymous", "unauthenticated").map(kind ->
                        DynamicTest.dynamicTest(method.getName() + ": " + kind, () -> {
                            Authentication principal = switch (kind) {
                                case "anonymous" -> new AnonymousAuthenticationToken("key", "anonymousUser",
                                        AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"));
                                case "unauthenticated" -> UsernamePasswordAuthenticationToken.unauthenticated("alice", null);
                                default -> null;
                            };
                            Object[] args = new Object[method.getParameterCount()];
                            args[0] = principal;
                            assertThatThrownBy(() -> method.invoke(provider, args))
                                    .isInstanceOf(InvocationTargetException.class)
                                    .hasCauseInstanceOf(AuthenticationCredentialsNotFoundException.class);
                            verifyNoInteractions(users, projects, nodes, nodeAccess, system, mapping, similar, scoring, rdf, provenance);
                        }))));
    }

    @Test
    void springWiresAllAdaptersAndCatalogueWithoutStartingExternalServices() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                    "tool-test", Map.of("jwt.expiration", "3600", "jwt.secret", "test-secret-with-at-least-thirty-two-bytes")));
            context.registerBean(UserService.class, () -> users);
            context.registerBean(ProjectService.class, () -> projects);
            context.registerBean(NodeService.class, () -> nodes);
            context.registerBean(NodeAccessService.class, () -> nodeAccess);
            context.registerBean(SystemService.class, () -> system);
            context.registerBean(MappingService.class, () -> mapping);
            context.registerBean(SimilarColumnsService.class, () -> similar);
            context.registerBean(SemanticCdeScoringService.class, () -> scoring);
            context.registerBean(RDFService.class, () -> rdf);
            context.registerBean(ProjectProvenanceService.class, () -> provenance);
            context.registerBean(ObjectMapper.class, () -> json);
            context.registerBean(SchemaService.class, () -> new SchemaService(json));
            context.registerBean(jakarta.validation.Validator.class, ToolTestSupport::validator);
            context.registerBean(DataCleaningService.class, () -> mock(DataCleaningService.class));
            context.registerBean(org.taniwha.config.RestTemplateConfig.class, org.taniwha.config.RestTemplateConfig::new);
            context.registerBean(org.taniwha.config.TrustedNodeProxyConfig.class, () -> mock(org.taniwha.config.TrustedNodeProxyConfig.class));
            context.registerBean(TrustedNodeSignatureService.class, TrustedNodeSignatureService::new);
            context.registerBean(org.taniwha.util.JwtTokenUtil.class, () -> mock(org.taniwha.util.JwtTokenUtil.class));
            context.registerBean(org.taniwha.tools.state.ToolJobStore.class, MemoryJobStore::new);
            context.registerBean(org.taniwha.tools.state.ToolInvocationStore.class, () -> mock(org.taniwha.tools.state.ToolInvocationStore.class));
            context.registerBean(SecurePoolParticipantService.class, () -> new SecurePoolParticipantService(nodes));
            context.registerBean(FHIRService.class, FHIRService::new);
            context.register(ToolAccess.class, MappingTools.class, DiscoveryTools.class,
                    TerminologyTools.class, ProvenanceTools.class, ToolCatalog.class, NodeToolClient.class,
                    NodeJobTracker.class, NodeMetadataTools.class, NodeDatasetTools.class, NodeFileTools.class,
                    WorkspaceTools.class, CsvTools.class, ToolInvocationGuard.class, ToolProxyConfiguration.class,
                    ToolAvailability.class, FhirTools.class, SecurePoolingTools.class, MappingPreparationTools.class, PlatformHelpTools.class);
            context.refresh();
            assertThat(context.getBean(ToolCatalog.class).operations()).hasSize(48);
            context.getBean(ToolCatalog.class).operations().forEach(tool -> {
                assertSchemaReferences(tool.inputSchema(), tool.inputSchema());
                assertSchemaReferences(tool.outputSchema(), tool.outputSchema());
            });
            var catalog=context.getBean(ToolCatalog.class);
            var roles=new org.taniwha.agents.platform.SpecialistRolePolicy(catalog);
            var bridge=new org.taniwha.agents.platform.AgentToolBridge(catalog,
                    List.copyOf(context.getBeansOfType(ToolProvider.class).values()),roles,json,
                    context.getBean(jakarta.validation.Validator.class),access,projects);
            var adapter=new org.taniwha.agents.mcp.McpToolAdapter(bridge,roles,access,json,
                    new io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper(json));
            assertThat(adapter.tools()).hasSize(catalog.operations().size());
            adapter.tools().forEach(specification->{
                com.fasterxml.jackson.databind.JsonNode input=json.valueToTree(specification.tool().inputSchema());
                com.fasterxml.jackson.databind.JsonNode output=json.valueToTree(specification.tool().outputSchema());
                assertSchemaReferences(input,input);
                assertSchemaReferences(output,output);
            });
            verifyNoInteractions(users, projects, nodes, nodeAccess, mapping, similar, scoring, rdf, provenance);
        }
    }

    private static void assertSchemaReferences(com.fasterxml.jackson.databind.JsonNode root,
                                               com.fasterxml.jackson.databind.JsonNode node) {
        if (node.has("$ref")) {
            String reference = node.path("$ref").asText();
            assertThat(reference).startsWith("#/");
            assertThat(root.at(reference.substring(1)).isMissingNode()).as(reference).isFalse();
        }
        node.elements().forEachRemaining(child -> assertSchemaReferences(root, child));
    }

    @Test
    void authenticatedCallerStillNeedsValidArgumentsAndBoundedEnrichment() {
        assertThatThrownBy(() -> mappings.suggest(caller, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> mappings.rankSimilar(caller, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> mappings.scoreCandidates(caller, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> mappings.enrich(caller, null)).isInstanceOf(IllegalArgumentException.class);
        var request = new MappingEnrichRequestDTO();
        Map<String, SuggestedMappingDTO> manyMappings = new java.util.HashMap<>();
        for (int i = 0; i < 251; i++) manyMappings.put("column" + i, new SuggestedMappingDTO());
        request.setHierarchy(List.of(manyMappings));
        assertThatThrownBy(() -> mappings.enrich(caller, request)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(mapping, similar, scoring);
    }

    @Test
    void cataloguePreservesTypedContractsAndNeverExposesCallerAsInput() {
        var catalog = new ToolCatalog(providers, ToolTestSupport.availability());
        assertThat(catalog.operations()).hasSize(13)
                .extracting(ToolCatalog.Descriptor::name).isSorted().doesNotHaveDuplicates();
        assertThat(catalog.operations()).allSatisfy(tool -> {
            assertThat(tool.inputType()).isNotEqualTo(Authentication.class);
            assertThat(tool.effect()).isIn(ToolOperation.Effect.READ_ONLY, ToolOperation.Effect.COMPUTE);
        });
        assertThat(catalog.operations()).filteredOn(t -> t.name().equals("mappings.suggest"))
                .singleElement().satisfies(t -> {
                    assertThat(t.inputType()).isEqualTo(MappingSuggestRequestDTO.class);
                    assertThat(t.outputType()).isEqualTo(MappingSuggestResponseDTO.class);
                });
        assertThatThrownBy(() -> catalog.operations().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void catalogueRejectsDuplicateNames() {
        assertThatThrownBy(() -> new ToolCatalog(List.of(mappings, mappings), ToolTestSupport.availability()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("duplicate");
    }

    @Test
    void catalogueRejectsContractsWithoutTrustedCallerParameter() {
        assertThatThrownBy(() -> new ToolCatalog(List.of(new InvalidProvider()), ToolTestSupport.availability()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("typed tool contract");
    }

    @Test
    void invalidColumnMetadataNeverReachesApplicationServices() {
        var input = new MappingSuggestRequestDTO();
        assertThatThrownBy(() -> mappings.suggest(caller, input)).isInstanceOf(IllegalArgumentException.class);
        var unnamed = column(null);
        unnamed.setColumn(" ");
        input.setElementFiles(List.of(unnamed));
        assertThatThrownBy(() -> mappings.suggest(caller, input)).isInstanceOf(IllegalArgumentException.class);
        input.setElementFiles(Arrays.asList(column(null), null));
        assertThatThrownBy(() -> mappings.suggest(caller, input)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(mapping);
    }

    @Test
    void terminologyDelegatesWithTrimmedQueryAndPreservesTerms() {
        var term = new OntologyTermDTO("123", "Feeding", "Ability", "http://snomed.info/sct/123");
        when(rdf.getSNOMEDTermSuggestionsStrict("feeding")).thenReturn(List.of(term));
        assertThat(terminology.searchSnomed(caller, new Search(" feeding "))).containsExactly(term);
        when(rdf.getClassSuggestionsStrict("Patient")).thenReturn(List.of(term));
        assertThat(terminology.searchClasses(caller, new Search("Patient"))).containsExactly(term);
        when(rdf.getClassFieldsStrict("Patient")).thenReturn(List.of(new FieldMetadataDTO("id", false, "string")));
        assertThat(terminology.classFields(caller, new ClassFields("Patient"))).hasSize(1);
    }

    @Test
    void suggestionsAuthorizeNodeReferencesAndKeepTypedHierarchy() {
        var input = new MappingSuggestRequestDTO();
        input.setElementFiles(List.of(column("n1"), column("n1")));
        when(users.userHasAccessToNode("alice", "n1")).thenReturn(true);
        var hierarchy = List.of(Map.of("Age", new SuggestedMappingDTO()));
        when(mapping.suggestMappings(input)).thenReturn(hierarchy);
        assertThat(mappings.suggest(caller, input).getHierarchy()).isSameAs(hierarchy);
        verify(users, times(1)).userHasAccessToNode("alice", "n1");
    }

    @Test
    void deniedNodeReferenceNeverReachesMappingService() {
        var input = new MappingSuggestRequestDTO();
        input.setElementFiles(List.of(column("forbidden")));
        assertThatThrownBy(() -> mappings.suggest(caller, input)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(mapping);
    }

    @Test
    void standaloneMetadataDoesNotRequireNodeCredentials() {
        var input = new MappingSuggestRequestDTO();
        input.setElementFiles(List.of(column(null)));
        when(mapping.suggestMappings(input)).thenReturn(null);
        assertThat(mappings.suggest(caller, input).getHierarchy()).isEmpty();
        verifyNoInteractions(users);
    }

    @Test
    void similarityValidatesLimitsAndAnchorAndDelegatesScores() {
        var request = new SimilarColumnsRequestDTO();
        request.setAnchor(column(null));
        request.setCandidates(List.of(column(null)));
        var scores = List.of(new SimilarColumnScoreDTO(null, "source.csv", "age", 0.9));
        when(similar.rank(request)).thenReturn(scores);
        assertThat(mappings.rankSimilar(caller, request)).isEqualTo(scores);
        request.setCandidates(java.util.Collections.nCopies(251, column(null)));
        assertThatThrownBy(() -> mappings.rankSimilar(caller, request)).isInstanceOf(IllegalArgumentException.class);
        verify(similar, times(1)).rank(request);
    }

    @Test
    void semanticScoresAreDelegatedWithoutFetchingRegistryOrChangingFallback() {
        var request = new SemanticCdeScoringRequestDTO(List.of("age"), List.of());
        var scores = List.of(new SemanticCdeCandidateScoreDTO("age.ttl", true, null, 0.8));
        when(scoring.scoreCandidates(request)).thenReturn(scores);
        assertThat(mappings.scoreCandidates(caller, request)).isEqualTo(scores);
    }

    @Test
    void enrichmentDoesNotMutateTheCallersNestedDraft() {
        var original = new SuggestedMappingDTO();
        original.setDescription("original");
        var request = new MappingEnrichRequestDTO();
        request.setHierarchy(List.of(Map.of("Age", original)));
        doAnswer(invocation -> {
            List<Map<String, SuggestedMappingDTO>> hierarchy = invocation.getArgument(0);
            hierarchy.get(0).get("Age").setDescription("enriched");
            return hierarchy;
        }).when(mapping).enrichHierarchy(anyList(), isNull(), any());
        var result = mappings.enrich(caller, request);
        assertThat(result.getHierarchy().get(0).get("Age").getDescription()).isEqualTo("enriched");
        assertThat(original.getDescription()).isEqualTo("original");
    }

    @Test
    void emptyEnrichmentDoesNotStartProcessing() {
        assertThat(mappings.enrich(caller, new MappingEnrichRequestDTO()).getHierarchy()).isEmpty();
        verifyNoInteractions(mapping);
    }

    @Test
    void discoveryFiltersByBothProjectAndNodePermission() {
        when(projects.getProjectNodeIds("p1")).thenReturn(List.of("n1", "n2"));
        when(nodes.getNodeSummaries()).thenReturn(List.of(node("n1"), node("n2"), node("n3")));
        when(users.userHasAccessToNode("alice", "n1")).thenReturn(true);
        when(users.userHasAccessToNode("alice", "n3")).thenReturn(true);
        assertThat(discovery.nodes(caller, new NodeQuery("p1")))
                .extracting(NodeRegistration::nodeId).containsExactly("n1");
    }

    @Test
    void projectSummaryDoesNotExposeUnauthorizedNodeIdsOrImages() throws Exception {
        when(projects.listProjectSummaries()).thenReturn(List.of(project("p1", "n1"), project("p2", "n2")));
        when(users.userHasAccessToNode("alice", "n1")).thenReturn(true);
        var summaries = discovery.projects(caller);
        assertThat(summaries).extracting(ProjectSummary::id).containsExactly("p1");
        assertThat(json.writeValueAsString(summaries)).doesNotContain("nodeIds", "imageUrl");
        assertThat(discovery.projects(admin)).hasSize(2);
    }

    @Test
    void metadataRequiresNodePermissionAndProjectMembershipBeforeNetworkCall() {
        when(users.userHasAccessToNode("alice", "n1")).thenReturn(true);
        when(projects.getProjectNodeIds("p1")).thenReturn(List.of("n2"));
        assertThatThrownBy(() -> discovery.metadata(caller, new NodeMetadataQuery("n1", "p1")))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> discovery.metadata(caller, new NodeMetadataQuery("n2", null)))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(nodeAccess);
    }

    @Test
    void metadataDistinguishesAvailableFromUnknownWithoutClaimingAbsence() {
        when(users.userHasAccessToNode("alice", "n1")).thenReturn(true);
        var query = new NodeMetadataQuery("n1", null);
        assertThat(discovery.metadata(caller, query).state()).isEqualTo(MetadataState.MISSING_OR_UNAVAILABLE);
        var metadata = new NodeMetadata();
        when(nodeAccess.getMetadata("n1")).thenReturn(metadata);
        assertThat(discovery.metadata(caller, query)).isEqualTo(new MetadataResult(metadata, MetadataState.AVAILABLE));
    }

    @Test
    void capabilityFlagsAreDelegatedNotReinterpretedAsHealth() {
        var flags = new SystemCapabilitiesDTO(true, false);
        when(system.getCapabilities()).thenReturn(flags);
        assertThat(discovery.capabilities(caller)).isSameAs(flags);
    }

    @Test
    void activityRequiresAdminBeforeReadingRecords() {
        assertThatThrownBy(() -> journal.listActivity(caller, new ActivityQuery("p1", 0, 10)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> journal.getActivity(caller, new EventQuery("p1", "e1")))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(provenance);
    }

    @Test
    void activityPaginationAndProjectScopedEventDelegateWithCaller() {
        var record = new ProjectProvenanceRecord();
        when(provenance.listActivity("p1", 1, 10, admin))
                .thenReturn(new PageImpl<>(List.of(record), PageRequest.of(1, 10), 25));
        var page = journal.listActivity(admin, new ActivityQuery("p1", 1, 10));
        assertThat(page.events()).containsExactly(record);
        assertThat(page.totalElements()).isEqualTo(25);
        assertThat(page.page()).isEqualTo(1);
        when(provenance.getActivity("p1", "e1", admin)).thenReturn(record);
        assertThat(journal.getActivity(admin, new EventQuery("p1", "e1"))).isSameAs(record);
    }

    @Test
    void provenanceExportRetainsApplicationAuthorization() {
        when(provenance.exportProvO("p1", caller)).thenThrow(new AccessDeniedException("denied"));
        assertThatThrownBy(() -> journal.export(caller, new ProjectQuery("p1")))
                .isInstanceOf(AccessDeniedException.class);
        when(provenance.exportProvO("p1", admin)).thenReturn(Map.of("@graph", List.of()));
        assertThat(journal.export(admin, new ProjectQuery("p1")).document()).containsKey("@graph");
    }

    @Test
    void newContractsRoundTripAndRejectUnsafeOrUnboundedArguments() throws Exception {
        var query = new NodeMetadataQuery(" n1 ", " p1 ");
        assertThat(json.readValue(json.writeValueAsString(query), NodeMetadataQuery.class)).isEqualTo(query);
        assertThatThrownBy(() -> new Search(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Search("a".repeat(501))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ClassFields("../secrets")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ActivityQuery("p1", -1, 10)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ActivityQuery("p1", 0, 201)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProjectQuery(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EventQuery("p1", "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NodeMetadataQuery("", null)).isInstanceOf(IllegalArgumentException.class);
    }

    private static ColumnInFileDTO column(String nodeId) {
        var column = new ColumnInFileDTO();
        column.setNodeId(nodeId);
        column.setFileName("source.csv");
        column.setColumn("age");
        return column;
    }

    private static NodeSummary node(String id) { return new NodeSummary(id, id, "node", "red", "https://node"); }

    private static ProjectSummaryDTO project(String id, String nodeId) {
        return new ProjectSummaryDTO(id, id, "project", List.of(nodeId));
    }

    static class InvalidProvider implements ToolProvider {
        @ToolOperation(name = "invalid.contract", description = "Invalid fixture")
        public String operation(String input) { return input; }
    }
}
