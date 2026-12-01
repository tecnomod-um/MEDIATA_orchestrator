package org.taniwha.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;
import org.taniwha.config.RestTemplateConfig;
import org.taniwha.config.TrustedNodeProxyConfig;
import org.taniwha.model.NodeInfo;
import org.taniwha.service.*;
import org.taniwha.tools.dto.NodeToolContracts.*;
import org.taniwha.util.JwtTokenUtil;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** Local umbrella deployment smoke; no production URL or credentials are accepted. */
@EnabledIfEnvironmentVariable(named = "MEDIATA_TOOL_DEPLOYMENT_SMOKE", matches = "true")
class NodeToolsDeploymentIT {
    @Test
    void manualAuthenticationAndToolNodeAccessWorkTogether() throws Exception {
        String central = "http://localhost:18088/taniwha";
        String nodeUrl = "http://localhost:18082";
        ObjectMapper json = new ObjectMapper();
        RestTemplate http = new RestTemplateConfig().getNodeProxyRestTemplate();
        JsonNode login = json.readTree(http.postForObject(central + "/api/user/login",
                Map.of("username", "admin", "password", "admin"), String.class));
        String jwt = login.path("token").asText();
        String tgt = login.path("tgt").asText();
        assertThat(jwt).isNotBlank(); assertThat(tgt).isNotBlank();
        HttpHeaders headers = new HttpHeaders(); headers.setBearerAuth(jwt); headers.set("Kerberos-TGT", tgt);
        JsonNode listed = json.readTree(http.exchange(central + "/nodes/connect/list", HttpMethod.GET,
                new HttpEntity<>(headers), String.class).getBody());
        String nodeId = null;
        for (JsonNode candidate : listed) if (nodeUrl.equals(candidate.path("serviceUrl").asText())) nodeId = candidate.path("nodeId").asText();
        assertThat(nodeId).as("Local node registered through umbrella launcher").isNotBlank();
        String id = nodeId;
        NodeInfo info = new NodeInfo(); info.setNodeId(id); info.setIp(nodeUrl); info.setName("Local deployment smoke"); info.setActive(true);
        NodeService nodes = mock(NodeService.class); when(nodes.findNodeById(id)).thenReturn(info);
        UserService users = mock(UserService.class); when(users.userHasAccessToNode("admin", id)).thenReturn(true);
        ProjectService projects = mock(ProjectService.class);
        TrustedNodeProxyConfig routes = mock(TrustedNodeProxyConfig.class);
        when(routes.resolveUpstreamBaseUrl(info)).thenReturn(Optional.of(nodeUrl));
        when(routes.resolveSharedSecret(info)).thenReturn(Optional.of(System.getenv("MEDIATA_SMOKE_NODE_SECRET")));
        JwtTokenUtil tokens = new JwtTokenUtil();
        ReflectionTestUtils.setField(tokens, "secret", System.getenv("MEDIATA_SMOKE_JWT_SECRET"));
        NodeAccessService authorization = mock(NodeAccessService.class);
        when(authorization.getServiceToken(id, tgt)).thenAnswer(invocation -> {
            JsonNode connected = json.readTree(http.exchange(central + "/nodes/connect/info/" + id,
                    HttpMethod.GET, new HttpEntity<>(headers), String.class).getBody());
            return Map.of("token", connected.path("token").asText());
        });
        ToolAccess access = new ToolAccess(users, projects);
        try (var stateClient = com.mongodb.client.MongoClients.create("mongodb://localhost:27017")) {
        String stateDatabase = "mediata_tool_smoke_" + java.util.UUID.randomUUID().toString().replace("-", "");
        try {
        var jobStore = new org.taniwha.tools.state.MongoToolJobStore(new org.springframework.data.mongodb.core.MongoTemplate(stateClient, stateDatabase));
        var client = new NodeToolClient(nodes, authorization, mock(ProjectProvenanceService.class), routes,
                new TrustedNodeSignatureService(), new RestTemplateConfig(), tokens, json, access);
        var context = new ToolCallContext(UsernamePasswordAuthenticationToken.authenticated("admin", null,
                AuthorityUtils.createAuthorityList("ROLE_ADMIN")), jwt, tgt,
                Set.of());
        var node = new Node(id, null);
        var metadata = new NodeMetadataTools(client, json);
        assertThat(metadata.health(context, node)).isNotBlank();
        assertThat(metadata.fdp(context, new FdpQuery(node, FdpResource.ROOT, null)).content()).isNotBlank();
        assertThat(metadata.metadata(context, node)).isNotNull();
        var files = new NodeFileTools(client, json, access);
        var listedFiles = files.list(context, new FilesQuery(node, Category.DATASETS));
        assertThat(listedFiles).isNotEmpty();
        var sample = listedFiles.stream().map(FileInfo::name).filter(name -> name.startsWith("sample_dataset_")).findFirst();
        assertThat(sample).as("Bundled non-clinical sample for profiling").isPresent();
        var datasets = new NodeDatasetTools(client, new NodeJobTracker(json, client, jobStore), json);
        var profile = new Datasets(node, List.of(sample.orElseThrow()));
        var result = datasets.profile(context.withApproval("datasets.profile", profile, java.time.Duration.ofMinutes(2)), profile);
        if (result.accepted()) {
            var query = new JobQuery(node, JobKind.DISCOVERY, result.jobId());
            long deadline = System.nanoTime() + java.time.Duration.ofSeconds(60).toNanos();
            JobResult completed;
            do {
                completed = datasets.result(context, query);
                if (!"RUNNING".equals(completed.state())) break;
                Thread.sleep(250);
            } while (System.nanoTime() < deadline);
            assertThat(completed.state()).isEqualTo("DONE");
        } else {
            assertThat(result.result().isArray()).isTrue();
            assertThat(result.result().size()).isPositive();
        }
        String metadataName = "tool-smoke-" + java.util.UUID.randomUUID() + ".csv";
        boolean created = false;
        try {
            var save = new ElementDocument(node, metadataName, "column,dataType\nAge,Integer\n");
            metadataName = files.saveElements(context.withApproval("node_files.save_elements", save, java.time.Duration.ofMinutes(2)), save).fileName();
            created = true;
            assertThat(files.readElements(context, new FileQuery(node, Category.DATASET_ELEMENTS, metadataName)).content()).contains("Age");
            var options = new org.taniwha.tools.dto.ProcessingToolContracts.CleaningOptions(); options.setRemoveEmptyRows(true);
            var clean = new Cleaning(node, Category.DATASET_ELEMENTS, metadataName, options);
            var cleaning = datasets.startCleaning(context.withApproval("cleaning.start", clean, java.time.Duration.ofMinutes(2)), clean);
            var cleaningQuery = new JobQuery(node, JobKind.CLEANING, cleaning.jobId());
            long deadline = System.nanoTime() + java.time.Duration.ofSeconds(30).toNanos();
            JobResult cleaned;
            do {
                cleaned = datasets.result(context, cleaningQuery);
                if (!"RUNNING".equals(cleaned.state())) break;
                Thread.sleep(100);
            } while (System.nanoTime() < deadline);
            assertThat(cleaned.state()).isEqualTo("DONE");
            String renamed = "renamed-" + metadataName;
            var rename = new RenameFile(node, Category.DATASET_ELEMENTS, metadataName, renamed);
            metadataName = files.rename(context.withApproval("node_files.rename", rename, java.time.Duration.ofMinutes(2)), rename).fileName();
            assertThat(files.readElements(context, new FileQuery(node, Category.DATASET_ELEMENTS, metadataName)).content()).contains("Age");
        } finally {
            if (created) {
                var delete = new FileQuery(node, Category.DATASET_ELEMENTS, metadataName);
                files.delete(context.withApproval("node_files.delete", delete, java.time.Duration.ofMinutes(2)), delete);
            }
        }
        verify(authorization, times(1)).getServiceToken(id, tgt);
        } finally { stateClient.getDatabase(stateDatabase).drop(); }
        }
    }
}
