package org.taniwha.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.taniwha.config.RestTemplateConfig;
import org.taniwha.config.TrustedNodeProxyConfig;
import org.taniwha.model.NodeInfo;
import org.taniwha.service.*;
import org.taniwha.tools.dto.NodeToolContracts.*;
import org.taniwha.util.JwtTokenUtil;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class NodeToolsTest {
    private final ObjectMapper json = new ObjectMapper();
    private final UserService users = mock(UserService.class);
    private final ProjectService projects = mock(ProjectService.class);
    private final NodeService nodes = mock(NodeService.class);
    private final NodeAccessService authorization = mock(NodeAccessService.class);
    private final ProjectProvenanceService provenance = mock(ProjectProvenanceService.class);
    private final TrustedNodeProxyConfig routes = mock(TrustedNodeProxyConfig.class);
    private final JwtTokenUtil tokens = mock(JwtTokenUtil.class);
    private final Node node = new Node("n1", "p1");
    private final ToolCallContext context = spy(new ToolCallContext(
            UsernamePasswordAuthenticationToken.authenticated("alice", null, AuthorityUtils.createAuthorityList("ROLE_USER")),
            "central", "tgt", Set.of()));
    private NodeToolClient client;
    private NodeMetadataTools metadata;
    private NodeFileTools files;
    private NodeDatasetTools datasets;
    private MockRestServiceServer server;
    private NodeInfo info;

    @BeforeEach
    void setUp() {
        // These tests isolate HTTP contracts; ToolPolicyTest exercises real approval checks.
        doNothing().when(context).requireApproval(anyString(), any());
        var http = new RestTemplateConfig();
        server = MockRestServiceServer.bindTo(http.getNodeProxyRestTemplate()).build();
        var access = new ToolAccess(users, projects);
        info = new NodeInfo(); info.setNodeId("n1"); info.setIp("https://node.example"); info.setName("Clinical node"); info.setActive(true);
        when(nodes.findNodeById("n1")).thenReturn(info);
        when(users.userHasAccessToNode("alice", "n1")).thenReturn(true);
        when(projects.getProjectNodeIds("p1")).thenReturn(List.of("n1"));
        when(routes.resolveUpstreamBaseUrl(info)).thenReturn(Optional.of("https://node.example"));
        when(routes.resolveSharedSecret(info)).thenReturn(Optional.empty());
        when(tokens.isUserAccessToken("central")).thenReturn(true);
        when(tokens.getUsernameFromToken("central")).thenReturn("alice");
        when(authorization.getServiceToken("n1", "tgt")).thenReturn(Map.of("token", "service-ticket"));
        client = new NodeToolClient(nodes, authorization, provenance, routes, new TrustedNodeSignatureService(), http, tokens, json, access);
        metadata = new NodeMetadataTools(client, json);
        files = new NodeFileTools(client, json, access);
        datasets = new NodeDatasetTools(client, new NodeJobTracker(json, client, new MemoryJobStore()), json);
    }

    private void expectValidation() {
        server.expect(requestTo("https://node.example/taniwha/node/validate"))
                .andExpect(method(HttpMethod.POST)).andExpect(header("Authorization", "Bearer central"))
                .andExpect(content().json("{\"kerberosToken\":\"service-ticket\"}"))
                .andRespond(withSuccess("{\"jwtNodeToken\":\"node-jwt\"}", MediaType.APPLICATION_JSON));
    }

    @Test
    void allFdpResourceRoutesAreFixedAndDoNotAcquireUserCredentials() {
        for (FdpResource kind : FdpResource.values()) {
            String id = Set.of(FdpResource.ROOT, FdpResource.CATALOGS, FdpResource.SPEC).contains(kind) ? null : "id-1";
            server.expect(request -> assertThat(request.getURI().toString()).startsWith("https://node.example/taniwha/fdp"))
                    .andExpect(method(HttpMethod.GET)).andRespond(withSuccess("metadata", MediaType.parseMediaType("text/turtle")));
            assertThat(metadata.fdp(ToolCallContext.readOnly(context.authentication()), new FdpQuery(node, kind, id)).content()).isEqualTo("metadata");
            server.verify(); server.reset();
        }
        verifyNoInteractions(authorization, tokens);
    }

    @Test
    void fileListingUsesKerberosExchangeAndReusesNodeScopedToken() {
        expectValidation();
        for (int i = 0; i < 2; i++) server.expect(requestTo("https://node.example/taniwha/api/files?category=DATASETS"))
                .andExpect(header("Authorization", "Bearer node-jwt"))
                .andRespond(withSuccess("[{\"name\":\"clinical.csv\",\"sizeBytes\":100,\"createdAtMs\":1,\"lastModifiedAtMs\":2}]", MediaType.APPLICATION_JSON));
        for (int i = 0; i < 2; i++) assertThat(files.list(context, new FilesQuery(node, Category.DATASETS)))
                .singleElement().satisfies(file -> assertThat(file.name()).isEqualTo("clinical.csv"));
        verify(authorization, times(1)).getServiceToken("n1", "tgt");
        verify(provenance, times(1)).recordUserNodeAccess("p1", "n1", "Clinical node", context.authentication());
        server.verify();
    }

    @Test
    void remainingNodeOperationsUseTheExistingManualEndpointContracts() throws Exception {
        expectValidation();
        server.expect(requestTo("https://node.example/taniwha/api/data/extractElements"))
                .andExpect(content().json("{\"fileNames\":[\"clinical.csv\"]}"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://node.example/taniwha/api/data/filterByNameList"))
                .andExpect(content().json("{\"multipleFileFilters\":[{\"fileName\":\"clinical.csv\",\"filters\":{},\"featureTypes\":{}}]}"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(request -> assertThat(request.getURI().getPath()).isEqualTo("/taniwha/api/files/clean/validate"))
                .andExpect(queryParam("name", "clinical.csv")).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        server.expect(request -> assertThat(request.getURI().getPath()).isEqualTo("/taniwha/api/files/clean/normalization-stats"))
                .andExpect(content().json("{\"columns\":[\"Age\"]}"))
                .andRespond(withSuccess("{\"columns\":{}}", MediaType.APPLICATION_JSON));
        server.expect(request -> assertThat(request.getURI().getPath()).isEqualTo("/taniwha/api/files/clean/start"))
                .andRespond(withStatus(HttpStatus.ACCEPTED).body("{\"jobId\":\"clean1\"}").contentType(MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://node.example/taniwha/api/harmonization/parse"))
                .andExpect(content().json("{\"fileMappings\":{\"source.csv\":[\"clinical.csv\"]},\"mappingSpec\":{}}"))
                .andRespond(withStatus(HttpStatus.ACCEPTED).body("{\"jobId\":\"parse1\"}").contentType(MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://node.example/taniwha/api/semantic-cde/datasets/clinical.csv/registry-matches"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://node.example/taniwha/api/semantic-cde/process"))
                .andExpect(content().json("{\"datasetFileName\":\"clinical.csv\",\"semanticCdePath\":\"index/item.ttl\",\"mappingIds\":[\"MAP-1\"]}"))
                .andRespond(withSuccess("{\"success\":true}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://node.example/taniwha/api/data/approximatePool"))
                .andExpect(content().json("{\"fileName\":\"clinical.csv\",\"filters\":{},\"featureTypes\":{}}"))
                .andRespond(withSuccess("{\"releaseId\":\"release1\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://node.example/taniwha/api/files/metadata/dcat"))
                .andRespond(withSuccess("@prefix dcat: <http://www.w3.org/ns/dcat#> .", MediaType.TEXT_PLAIN));
        server.expect(requestTo("https://node.example/taniwha/api/fairdatapoint/sync"))
                .andRespond(withSuccess("{\"success\":true}", MediaType.APPLICATION_JSON));
        datasets.elements(context, new Datasets(node, List.of("clinical.csv")));
        datasets.filter(context, new FilterDatasets(node, List.of(new DatasetFilter("clinical.csv", null, Map.of()))));
        datasets.validateCleaning(context, new Cleaning(node, Category.DATASETS, "clinical.csv", new org.taniwha.tools.dto.ProcessingToolContracts.CleaningOptions()));
        datasets.normalization(context, new Normalization(node, Category.DATASETS, "clinical.csv", List.of("Age"), null));
        assertThat(datasets.startCleaning(context, new Cleaning(node, Category.DATASETS, "clinical.csv", null)).accepted()).isTrue();
        assertThat(datasets.harmonize(context, new Harmonization(node, Map.of("source.csv", List.of("clinical.csv")), ToolTestSupport.mappingSpec(), null)).accepted()).isTrue();
        datasets.registryMatches(context, new FileQuery(node, Category.DATASETS, "clinical.csv"));
        datasets.processSemantic(context, new SemanticProcess(node, "clinical.csv", "index/item.ttl", List.of("MAP-1"), null));
        datasets.approximatePool(context, new Pooling(node, new DatasetFilter("clinical.csv", null, Map.of())));
        assertThat(metadata.dcat(context, node).content()).contains("dcat");
        assertThat(metadata.publish(context, node).content()).contains("true");
        server.verify();
    }

    @Test
    void elementSaveRenameAndDeleteDoNotFetchFileContents() {
        expectValidation();
        server.expect(request -> assertThat(request.getURI().getPath()).isEqualTo("/taniwha/api/files/save_dataset_elements"))
                .andExpect(content().string("Age,Integer"))
                .andRespond(withSuccess("Saved", MediaType.TEXT_PLAIN));
        server.expect(request -> assertThat(request.getURI().getPath()).isEqualTo("/taniwha/api/files/rename"))
                .andExpect(queryParam("from", "old.csv")).andExpect(queryParam("to", "new.csv"))
                .andRespond(withSuccess());
        server.expect(request -> assertThat(request.getURI().getPath()).isEqualTo("/taniwha/api/files"))
                .andExpect(method(HttpMethod.DELETE)).andExpect(queryParam("name", "new.csv"))
                .andRespond(withSuccess());
        assertThat(files.saveElements(context, new ElementDocument(node, "elements.csv", "Age,Integer")).fileName()).isEqualTo("elements_elements.csv");
        files.rename(context, new RenameFile(node, Category.DATASET_ELEMENTS, "old.csv", "new.csv"));
        files.delete(context, new FileQuery(node, Category.DATASET_ELEMENTS, "new.csv"));
        server.verify();
    }

    @Test
    void legacyNormalizationBoundsForFiveOrFewerObservationsAreSuppressed() {
        expectValidation();
        server.expect(request -> assertThat(request.getURI().getPath()).isEqualTo("/taniwha/api/files/clean/normalization-stats"))
                .andRespond(withSuccess("{\"columns\":{\"rare\":{\"min\":42,\"max\":42,\"validCount\":5},\"released\":{\"present\":true,\"min\":20,\"max\":70,\"validCount\":6,\"invalidCount\":1}}}", MediaType.APPLICATION_JSON));
        var result = datasets.normalization(context, new Normalization(node, Category.DATASETS, "clinical.csv", List.of("rare", "released"), null));
        assertThat(result.path("columns").path("rare").toString()).isEqualTo("{\"suppressed\":true}");
        assertThat(result.path("columns").path("released").path("min").asInt()).isEqualTo(20);
        assertThat(result.path("columns").path("released").has("invalidCount")).isFalse();
        server.verify();
    }

    @Test
    void literalPlusInFileNamesIsNotChangedIntoASpace() {
        expectValidation();
        server.expect(request -> assertThat(request.getURI().getRawQuery()).contains("name=age%2Bscore.csv"))
                .andRespond(withSuccess());
        files.delete(context, new FileQuery(node, Category.DATASET_ELEMENTS, "age+score.csv"));
        server.verify();
    }

    @Test
    void deniedNodeOrProjectNeverContactsTheNode() {
        when(users.userHasAccessToNode("alice", "n1")).thenReturn(false);
        assertThatThrownBy(() -> metadata.fdp(context, new FdpQuery(node, FdpResource.ROOT, null))).isInstanceOf(AccessDeniedException.class);
        when(users.userHasAccessToNode("alice", "n1")).thenReturn(true);
        when(projects.getProjectNodeIds("p1")).thenReturn(List.of("other"));
        assertThatThrownBy(() -> metadata.fdp(context, new FdpQuery(node, FdpResource.ROOT, null))).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(nodes, authorization);
    }

    @Test
    void centralTokenCannotBeSubstitutedForAnotherPrincipal() {
        when(tokens.getUsernameFromToken("central")).thenReturn("mallory");
        assertThatThrownBy(() -> files.list(context, new FilesQuery(node, Category.DATASETS)))
                .isInstanceOf(org.springframework.security.authentication.AuthenticationCredentialsNotFoundException.class);
        verifyNoInteractions(authorization);
    }

    @Test
    void writesAndProcessingFailClosedWithoutHostGrant() {
        ToolCallContext readOnly = ToolCallContext.readOnly(context.authentication());
        assertThatThrownBy(() -> datasets.profile(readOnly, new Datasets(node, List.of("a.csv")))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> files.delete(readOnly, new FileQuery(node, Category.DATASETS, "a.csv"))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> metadata.publish(readOnly, node)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(authorization);
    }

    @Test
    void noToolCanReadDatasetRows() {
        assertThatThrownBy(() -> files.readElements(context, new FileQuery(node, Category.DATASETS, "patient.csv")))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(authorization);
    }

    @Test
    void synchronousProfilingRetainsNodeDisclosureFlags() {
        expectValidation();
        server.expect(requestTo("https://node.example/taniwha/api/data/processList"))
                .andExpect(content().json("{\"fileNames\":[\"clinical.csv\"]}"))
                .andRespond(withSuccess("[{\"fileName\":\"clinical.csv\",\"disclosureWithheld\":true,\"continuousFeatures\":[]}]", MediaType.APPLICATION_JSON));
        ProcessingResult result = datasets.profile(context, new Datasets(node, List.of("clinical.csv")));
        assertThat(result.accepted()).isFalse();
        assertThat(result.result().get(0).path("disclosureWithheld").asBoolean()).isTrue();
        server.verify();
    }

    @Test
    void jobsAreOwnedScopedAndResultsAreReadOnceFromNode() {
        expectValidation();
        server.expect(requestTo("https://node.example/taniwha/api/data/processList"))
                .andRespond(withStatus(HttpStatus.ACCEPTED).body("{\"jobId\":\"job1\",\"progress\":true}").contentType(MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://node.example/taniwha/api/data/processList/status/job1"))
                .andRespond(withSuccess("{\"state\":\"RUNNING\",\"percent\":30}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://node.example/taniwha/api/data/processList/status/job1"))
                .andRespond(withSuccess("{\"state\":\"DONE\",\"percent\":100}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://node.example/taniwha/api/data/processList/result/job1"))
                .andRespond(withSuccess("[{\"fileName\":\"clinical.csv\"}]", MediaType.APPLICATION_JSON));
        assertThat(datasets.profile(context, new Datasets(node, List.of("clinical.csv"))).jobId()).isEqualTo("job1");
        var query = new JobQuery(node, JobKind.DISCOVERY, "job1");
        assertThat(datasets.result(context, query).state()).isEqualTo("RUNNING");
        var result = datasets.result(context, query);
        assertThat(result.state()).isEqualTo("DONE");
        ((com.fasterxml.jackson.databind.node.ObjectNode) result.result().get(0)).put("fileName", "mutated");
        assertThat(datasets.result(context, query).result().get(0).path("fileName").asText()).isEqualTo("clinical.csv");
        var bob = ToolCallContext.readOnly(UsernamePasswordAuthenticationToken.authenticated("bob", null, List.of()));
        when(users.userHasAccessToNode("bob", "n1")).thenReturn(true);
        assertThatThrownBy(() -> datasets.result(bob, query)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> datasets.result(context, new JobQuery(node, JobKind.CLEANING, "job1"))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> datasets.result(context, new JobQuery(node, JobKind.DISCOVERY, "manual-job"))).isInstanceOf(AccessDeniedException.class);
        server.verify();
    }

    @Test
    void unsignedHttpResponsesAreRejectedAndWeakSecretsNeverSendRequests() {
        when(routes.resolveUpstreamBaseUrl(info)).thenReturn(Optional.of("http://node.example"));
        assertThatThrownBy(() -> metadata.fdp(context, new FdpQuery(node, FdpResource.ROOT, null)))
                .isInstanceOf(NodeToolClient.NodeToolException.class).hasMessageContaining("strong");
        when(routes.resolveSharedSecret(info)).thenReturn(Optional.of("x".repeat(32)));
        server.expect(requestTo("http://node.example/taniwha/fdp"))
                .andExpect(header(TrustedNodeSignatureService.REQUEST_SIGNATURE_HEADER, org.hamcrest.Matchers.notNullValue()))
                .andRespond(withSuccess("unsigned", MediaType.TEXT_PLAIN));
        assertThatThrownBy(() -> metadata.fdp(context, new FdpQuery(node, FdpResource.ROOT, null)))
                .isInstanceOf(NodeToolClient.NodeToolException.class).hasMessageContaining("signature");
        server.verify();
    }

    @Test
    void redirectsAndSensitiveErrorBodiesAreNotRelayed() {
        server.expect(requestTo("https://node.example/taniwha/fdp"))
                .andRespond(withStatus(HttpStatus.FOUND).header("Location", "https://attacker.example"));
        assertThatThrownBy(() -> metadata.fdp(context, new FdpQuery(node, FdpResource.ROOT, null)))
                .hasMessageContaining("redirects").hasMessageNotContaining("attacker");
        server.verify(); server.reset();
        server.expect(requestTo("https://node.example/taniwha/fdp"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body("patient-secret"));
        assertThatThrownBy(() -> metadata.fdp(context, new FdpQuery(node, FdpResource.ROOT, null)))
                .hasMessageNotContaining("patient-secret");
        server.verify();
    }

    @Test
    void requestContractsRejectPathTraversalAndRawUrls() throws Exception {
        for (String value : List.of("../x", "x/y", "x\\y", "%2e%2e", "https://host", "x?y")) {
            assertThatThrownBy(() -> new FileQuery(node, Category.DATASETS, value)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new FdpQuery(node, FdpResource.DATASET, value)).isInstanceOf(IllegalArgumentException.class);
        }
        var reference = new FileQuery(node, Category.DATASET_ELEMENTS, "clinical elements.csv");
        assertThat(json.readValue(json.writeValueAsString(reference), FileQuery.class)).isEqualTo(reference);
        assertThat(context.toString()).doesNotContain("central", "tgt");
    }

    @Test
    void completedJobsSurviveTrackerReplacement() {
        NodeToolClient transport = mock(NodeToolClient.class);
        var store = new MemoryJobStore();
        store.remember("alice", "n1", JobKind.CLEANING, "job1");
        var job = store.find("alice", "n1", JobKind.CLEANING, "job1");
        store.claimResult(job); store.completeResult(job, "{\"message\":\"done\"}");
        var tracker = new NodeJobTracker(json, transport, store);
        assertThat(tracker.result(context, new JobQuery(node, JobKind.CLEANING, "job1")).result().path("message").asText()).isEqualTo("done");
        verify(transport).requireAccess(context, node);
    }
}
