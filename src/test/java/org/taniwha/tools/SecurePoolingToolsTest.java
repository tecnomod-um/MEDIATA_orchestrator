package org.taniwha.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.taniwha.dto.SecurePoolParticipant;
import org.taniwha.service.SecurePoolParticipantService;
import org.taniwha.tools.dto.FilterToolContracts;
import org.taniwha.tools.dto.NodeToolContracts.Node;
import org.taniwha.tools.dto.SecurePoolingContracts.*;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.time.Duration;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SecurePoolingToolsTest {
    private final ObjectMapper json = new ObjectMapper();
    private final NodeToolClient client = mock(NodeToolClient.class);
    private final SecurePoolParticipantService registry = mock(SecurePoolParticipantService.class);
    private final Node a = new Node("a", "project-a");
    private final Node b = new Node("b", "project-b");
    private final Request request = new Request(
            List.of(new Source(b, "b.csv", null), new Source(a, "a.csv", null)),
            List.of(new Feature("age", FeatureType.continuous,
                    List.of(new Member("a", "a.csv", "age"), new Member("b", "b.csv", "years")))));
    private ToolCallContext context = new ToolCallContext(
            new UsernamePasswordAuthenticationToken("caller", "credentials", List.of()),
            "central-token", "tgt", "pool-test", Set.of())
            .withApproval("datasets.secure_pool", request, Duration.ofMinutes(1));
    private final Map<String, KeyPair> keys = new HashMap<>();
    private final List<String> events = new ArrayList<>();
    private final Map<String, JsonNode> offers = new LinkedHashMap<>();
    private final Map<String, JsonNode> contributions = new LinkedHashMap<>();
    private SecurePoolingTools tools;
    private JsonNode manifest;
    private String hash;
    private String session;
    private String failAt;
    private String tamperAt;
    private String invalidResult;
    private String malformedAt;
    private boolean cleanupFailure;

    @BeforeEach void setup() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keys.put("a", generator.generateKeyPair());
        keys.put("b", generator.generateKeyPair());
        when(registry.participants(List.of("a", "b"))).thenReturn(List.of(
                new SecurePoolParticipant("a", publicKey("a")), new SecurePoolParticipant("b", publicKey("b"))));
        doAnswer(call -> { events.add("access:" + ((Node) call.getArgument(1)).nodeId()); return null; })
                .when(client).requireAccess(any(), any());
        when(client.request(any(), any(), any(), anyString(), anyMap(), any(), anyBoolean(), any()))
                .thenAnswer(call -> {
                    assertThat((ToolCallContext) call.getArgument(0)).isSameAs(context);
                    Node node = call.getArgument(1);
                    HttpMethod method = call.getArgument(2);
                    String path = call.getArgument(3);
                    assertThat((Map<?, ?>) call.getArgument(4)).isEmpty();
                    assertThat((boolean) call.getArgument(6)).isTrue();
                    String operation = method == HttpMethod.GET ? "health" : method == HttpMethod.DELETE ? "cleanup"
                            : path.substring(path.lastIndexOf('/') + 1);
                    String event = operation + ":" + node.nodeId();
                    events.add(event);
                    if ((event.equals(failAt) && !operation.equals("prepare")) || (cleanupFailure && event.equals("cleanup:a")))
                        throw new NodeToolClient.NodeToolException(502, "peer unavailable");
                    if (operation.equals("health")) {
                        assertThat(path).isEqualTo("/node/health");
                        assertThat((Object) call.getArgument(5)).isNull();
                        assertThat((MediaType) call.getArgument(7)).isEqualTo(MediaType.TEXT_PLAIN);
                        return reply(Map.of());
                    }
                    if (operation.equals("cleanup")) {
                        assertThat(path).isEqualTo("/api/data/securePool/" + session);
                        assertThat((Object) call.getArgument(5)).isNull();
                        assertThat((MediaType) call.getArgument(7)).isEqualTo(MediaType.ALL);
                        return reply(Map.of());
                    }
                    assertThat(path).isEqualTo("/api/data/securePool/" + operation);
                    assertThat((MediaType) call.getArgument(7)).isEqualTo(MediaType.APPLICATION_JSON);
                    JsonNode body = json.valueToTree(call.getArgument(5));
                    if (operation.equals("prepare")) {
                        assertFields(body, "manifest", "nodeId");
                        assertThat(body.path("nodeId").asText()).isEqualTo(node.nodeId());
                        // Hash the actual serialized manifest, not a reconstruction of its fields.
                        String serialized = body.path("manifest").asText();
                        JsonNode parsed = json.readTree(serialized);
                        if (manifest == null) {
                            manifest = parsed;
                            hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                                    .digest(serialized.getBytes(StandardCharsets.UTF_8)));
                            session = parsed.path("sessionId").asText();
                        } else assertThat(parsed).isEqualTo(manifest);
                        if (event.equals(failAt)) throw new NodeToolClient.NodeToolException(502, "peer unavailable");
                        if (event.equals(malformedAt)) return new NodeToolClient.Reply(200, "application/json", "{".getBytes(StandardCharsets.UTF_8));
                        var envelope = envelope(node.nodeId(), event);
                        offers.put(node.nodeId(), json.valueToTree(envelope));
                        return reply(envelope);
                    }
                    assertThat(body.path("sessionId").asText()).isEqualTo(session);
                    assertThat(body.path("offers")).isEqualTo(json.valueToTree(offers.values()));
                    if (event.equals(malformedAt)) return new NodeToolClient.Reply(200, "application/json", "{".getBytes(StandardCharsets.UTF_8));
                    if (operation.equals("mask")) {
                        assertFields(body, "sessionId", "offers");
                        var envelope = envelope(node.nodeId(), event);
                        contributions.put(node.nodeId(), json.valueToTree(envelope));
                        return reply(envelope);
                    }
                    assertThat(operation).isEqualTo("finish");
                    assertThat(node).isEqualTo(a);
                    assertFields(body, "sessionId", "offers", "contributions");
                    assertThat(body.path("contributions")).isEqualTo(json.valueToTree(contributions.values()));
                    return reply(result());
                });
        tools = new SecurePoolingTools(client, registry, json);
    }

    @Test void signedTwoNodeProtocolPreservesWireShapeAndReturnsOnlyAggregate() throws Exception {
        Result result = tools.pool(context, request);
        assertThat(result.protocol()).isEqualTo("pairwise-masked-v1");
        assertThat(result.manifestHash()).isEqualTo(hash);
        assertThat(result.features().get("age").counts()).containsExactly(12L, 15L);
        assertThat(result.participants()).containsExactly("a", "b");
        assertThat(events).containsExactly("access:a", "access:b", "health:a", "health:b",
                "prepare:a", "prepare:b", "mask:a", "mask:b", "finish:a", "cleanup:a", "cleanup:b");
        assertFields(manifest, "sessionId", "createdAt", "participants", "sources", "features");
        assertThat(manifest.path("createdAt").asLong()).isPositive();
        assertThat(manifest.path("participants")).isEqualTo(json.valueToTree(List.of(
                new SecurePoolParticipant("a", publicKey("a")), new SecurePoolParticipant("b", publicKey("b")))));
        assertThat(manifest.path("sources")).isEqualTo(json.readTree("[{\"nodeId\":\"b\",\"fileName\":\"b.csv\",\"filters\":{}},{\"nodeId\":\"a\",\"fileName\":\"a.csv\",\"filters\":{}}]"));
        assertThat(manifest.path("features")).isEqualTo(json.valueToTree(request.features()));
    }

    @Test void allAccessChecksPrecedeAnyTransport() {
        doThrow(new AccessDeniedException("denied")).when(client).requireAccess(context, b);
        assertThatThrownBy(() -> tools.pool(context, request)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(registry);
        verify(client, never()).request(any(), any(), any(), anyString(), anyMap(), any(), anyBoolean(), any());
    }

    @Test void typedFilterDocumentUsesExistingStructuredManifestWireShape() throws Exception {
        var filter = new FilterToolContracts.FilterDocument(FilterToolContracts.LogicalOperator.OR,
                Map.of("age", new FilterToolContracts.FeatureFilter(List.of(
                        new FilterToolContracts.Condition(FilterToolContracts.Comparison.BETWEEN,
                                FilterToolContracts.FeatureType.CONTINUOUS, List.of("18", "65")),
                        new FilterToolContracts.Condition(FilterToolContracts.Comparison.GREATER,
                                FilterToolContracts.FeatureType.CONTINUOUS, List.of("80"))),
                        List.of(FilterToolContracts.LogicalOperator.OR))));
        var filtered = new Request(List.of(new Source(b, "b.csv", null), new Source(a, "a.csv", filter)),
                request.features());
        context = context.withApproval("datasets.secure_pool", filtered, Duration.ofMinutes(1));

        Result result = tools.pool(context, filtered);

        assertThat(result.manifestHash()).isEqualTo(hash);
        assertThat(result.features().get("age").counts()).containsExactly(12L, 15L);
        assertThat(manifest.path("sources").get(0).path("filters")).isEqualTo(json.readTree("{}"));
        assertThat(manifest.path("sources").get(1)).isEqualTo(json.readTree("""
                {"nodeId":"a","fileName":"a.csv","filters":{
                  "operator":"OR","conditions":{"age":{
                    "conditions":[
                      {"type":"between","filterType":"continuous","value":["18","65"]},
                      {"type":"greater","filterType":"continuous","value":"80"}
                    ],"operators":["OR"]
                  }}
                }}
                """));
        assertThat(events).endsWith("finish:a", "cleanup:a", "cleanup:b");
    }

    @Test void missingApprovalCannotStartProtocol() {
        var unapproved = ToolCallContext.readOnly(context.authentication());
        assertThatThrownBy(() -> tools.pool(unapproved, request)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(registry);
        verify(client, never()).request(any(), any(), any(), anyString(), anyMap(), any(), anyBoolean(), any());
    }

    @Test void secondNodeCredentialFailurePreventsEveryPrepare() {
        failAt = "health:b";
        assertThatThrownBy(() -> tools.pool(context, request)).isInstanceOf(NodeToolClient.NodeToolException.class);
        assertThat(events).containsExactly("access:a", "access:b", "health:a", "health:b");
    }

    @ParameterizedTest @ValueSource(strings = {"prepare:a", "prepare:b", "mask:a", "mask:b"})
    void partialFailureNeverFinishesAndCleansEveryAttemptedNode(String failure) {
        failAt = failure;
        assertUnknownFailure();
        assertThat(events).doesNotContain("finish:a");
        assertThat(events).contains("cleanup:a");
        if (!failure.equals("prepare:a")) assertThat(events).contains("cleanup:b");
        else assertThat(events).doesNotContain("cleanup:b");
    }

    @ParameterizedTest @ValueSource(strings = {"prepare:b", "mask:b", "wrong-node", "wrong-hash", "foreign-key"})
    void invalidSignedEnvelopesFailClosed(String tamper) {
        tamperAt = tamper;
        assertInvalidFailure();
        assertThat(events).doesNotContain("finish:a").contains("cleanup:a", "cleanup:b");
    }

    @ParameterizedTest @ValueSource(strings = {"protocol", "hash", "participants", "epsilon", "features", "overlap", "counts", "variance",
            "boundaries-descending", "boundaries-duplicate", "boundaries-null", "boundaries-out-of-range",
            "type-mismatch", "simultaneous-domains", "missing-domains",
            "noise-empty", "noise-null-entry", "noise-zero", "noise-negative", "noise-nonfinite",
            "noise-sum-mismatch", "noise-too-many"})
    void invalidFinalAggregateIsNeverReturned(String invalid) {
        invalidResult = invalid;
        assertInvalidFailure();
        assertThat(events).contains("finish:a", "cleanup:a", "cleanup:b");
    }

    @Test void cleanupContinuesAfterFirstDeleteFailsAndPreservesReleasedResult() throws Exception {
        cleanupFailure = true;
        assertThat(tools.pool(context, request).features()).containsKey("age");
        assertThat(events).endsWith("cleanup:a", "cleanup:b");
    }

    @Test void cleanupFailureDoesNotHideOriginalProtocolFailure() {
        failAt = "mask:b";
        cleanupFailure = true;
        assertUnknownFailure();
        assertThat(events).doesNotContain("finish:a").endsWith("cleanup:a", "cleanup:b");
    }

    @Test void finishTransportFailureReleasesNoResultAndCleansAllNodes() {
        failAt = "finish:a";
        assertUnknownFailure();
        assertThat(events).endsWith("finish:a", "cleanup:a", "cleanup:b");
    }

    @ParameterizedTest @ValueSource(strings = {"prepare:b", "mask:b", "finish:a"})
    void malformedJsonFailsWithKnownUnknownOutcomeAndCleanup(String event) {
        malformedAt = event;
        assertInvalidFailure();
        assertThat(events).endsWith("cleanup:a", "cleanup:b");
        if (!event.equals("finish:a")) assertThat(events).doesNotContain("finish:a");
    }

    private void assertUnknownFailure() {
        assertThatThrownBy(() -> tools.pool(context, request)).isInstanceOfSatisfying(ToolException.class, failure -> {
            assertThat(failure.error().code()).isEqualTo(ToolError.Code.OUTCOME_UNKNOWN);
            assertThat(failure.error().outcome()).isEqualTo(ToolError.Outcome.UNKNOWN);
            assertThat(failure.error().retry()).isEqualTo(ToolError.Retry.RECONCILE_FIRST);
        });
    }

    private void assertInvalidFailure() {
        assertThatThrownBy(() -> tools.pool(context, request)).isInstanceOfSatisfying(ToolException.class, failure -> {
            assertThat(failure.error().code()).isEqualTo(ToolError.Code.INVALID_DEPENDENCY_RESPONSE);
            assertThat(failure.error().outcome()).isEqualTo(ToolError.Outcome.UNKNOWN);
            assertThat(failure.error().retry()).isEqualTo(ToolError.Retry.RECONCILE_FIRST);
        });
    }

    private Object envelope(String node, String event) throws Exception {
        var payload = json.createObjectNode().put("nodeId", node).put("manifestHash", hash);
        if (node.equals("b") && "wrong-node".equals(tamperAt)) payload.put("nodeId", "a");
        if (node.equals("b") && "wrong-hash".equals(tamperAt)) payload.put("manifestHash", "0".repeat(64));
        if (event.startsWith("prepare")) {
            payload.put("exchangeKey", Base64.getEncoder().encodeToString(new byte[32]));
            payload.set("features", json.valueToTree(Map.of("age", Map.of(
                    "domain", new Domain(List.of(0.0, 100.0), null, null, FeatureType.continuous, true, false),
                    "noiseVariance", 1.0, "noiseComponents", List.of(1.0)))));
            payload.set("costs", json.valueToTree(Map.of("a.csv", 0.5)));
        } else {
            payload.put("transcriptHash", "1".repeat(64));
            payload.put("vector", Base64.getEncoder().encodeToString(new byte[16]));
        }
        String text = json.writeValueAsString(payload);
        var signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(keys.get(node.equals("b") && "foreign-key".equals(tamperAt) ? "a" : node).getPrivate());
        signer.update(text.getBytes(StandardCharsets.UTF_8));
        byte[] signature = signer.sign();
        if (event.equals(tamperAt)) signature[0] ^= 1;
        return new SecurePoolingTools.Envelope(text, Base64.getEncoder().encodeToString(signature));
    }

    private JsonNode result() {
        var histogram = new Histogram(new Domain(List.of(0.0, 100.0), null, null,
                FeatureType.continuous, true, false), List.of(12L, 15L), 2.0, List.of(1.0, 1.0));
        var result = json.valueToTree(new Result("pairwise-masked-v1", hash, Map.of("age", histogram),
                0.5, List.of("a", "b"), Map.of()));
        var mutable = (com.fasterxml.jackson.databind.node.ObjectNode) result;
        if (invalidResult == null) return result;
        var histogramNode = (com.fasterxml.jackson.databind.node.ObjectNode) result.path("features").path("age");
        var domainNode = (com.fasterxml.jackson.databind.node.ObjectNode) histogramNode.path("domain");
        switch (invalidResult) {
            case "protocol" -> mutable.put("protocol", "unmasked");
            case "hash" -> mutable.put("manifestHash", "0".repeat(64));
            case "participants" -> mutable.set("participants", json.valueToTree(List.of("a")));
            case "epsilon" -> mutable.put("rowEpsilon", 0);
            case "features" -> mutable.set("features", json.createObjectNode());
            case "overlap" -> mutable.set("unavailable", json.valueToTree(Map.of("age", "missing")));
            case "counts" -> ((com.fasterxml.jackson.databind.node.ObjectNode) result.path("features").path("age"))
                    .set("counts", json.valueToTree(List.of(1)));
            case "variance" -> ((com.fasterxml.jackson.databind.node.ObjectNode) result.path("features").path("age"))
                    .put("noiseVariance", -1);
            case "boundaries-descending" -> domainNode.set("boundaries", json.valueToTree(List.of(100.0, 0.0)));
            case "boundaries-duplicate" -> domainNode.set("boundaries", json.valueToTree(List.of(0.0, 0.0)));
            case "boundaries-null" -> domainNode.set("boundaries", json.valueToTree(Arrays.asList(0.0, null)));
            case "boundaries-out-of-range" -> domainNode.set("boundaries", json.valueToTree(List.of(0.0, 1_000_000_001.0)));
            case "type-mismatch" -> domainNode.put("type", "date");
            case "simultaneous-domains" -> domainNode.set("categories", json.valueToTree(List.of("young", "old")));
            case "missing-domains" -> domainNode.putNull("boundaries");
            case "noise-empty" -> histogramNode.set("noiseComponents", json.createArrayNode());
            case "noise-null-entry" -> histogramNode.set("noiseComponents", json.valueToTree(Arrays.asList(2.0, null)));
            case "noise-zero" -> histogramNode.set("noiseComponents", json.valueToTree(List.of(2.0, 0.0)));
            case "noise-negative" -> histogramNode.set("noiseComponents", json.valueToTree(List.of(3.0, -1.0)));
            case "noise-nonfinite" -> histogramNode.set("noiseComponents", json.valueToTree(List.of(1.0, Double.NaN)));
            case "noise-sum-mismatch" -> histogramNode.set("noiseComponents", json.valueToTree(List.of(1.0, 2.0)));
            case "noise-too-many" -> histogramNode.set("noiseComponents", json.valueToTree(Collections.nCopies(1025, 2.0 / 1025)));
            default -> throw new AssertionError(invalidResult);
        }
        return result;
    }

    private String publicKey(String node) { return Base64.getEncoder().encodeToString(keys.get(node).getPublic().getEncoded()); }
    private NodeToolClient.Reply reply(Object body) throws Exception {
        return new NodeToolClient.Reply(200, "application/json", json.writeValueAsBytes(body));
    }
    private static void assertFields(JsonNode node, String... names) {
        var fields = new ArrayList<String>();
        node.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactlyInAnyOrder(names);
    }
}
