package org.taniwha.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.*;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;
import org.taniwha.config.RestTemplateConfig;
import org.taniwha.config.TrustedNodeProxyConfig;
import org.taniwha.model.NodeInfo;
import org.taniwha.service.NodeAccessService;
import org.taniwha.service.NodeService;
import org.taniwha.service.ProjectProvenanceService;
import org.taniwha.service.TrustedNodeSignatureService;
import org.taniwha.tools.dto.NodeToolContracts.Node;
import org.taniwha.util.JwtTokenUtil;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Package-private transport methods are used only by the closed domain adapters. */
@Component
public class NodeToolClient {
    private final NodeService nodes;
    private final NodeAccessService authorization;
    private final ProjectProvenanceService provenance;
    private final TrustedNodeProxyConfig routes;
    private final TrustedNodeSignatureService signatures;
    private final RestTemplateConfig http;
    private final JwtTokenUtil tokens;
    private final ObjectMapper json;
    private final ToolAccess access;

    public NodeToolClient(NodeService nodes, NodeAccessService authorization, ProjectProvenanceService provenance,
                          TrustedNodeProxyConfig routes, TrustedNodeSignatureService signatures,
                          RestTemplateConfig http, JwtTokenUtil tokens, ObjectMapper json, ToolAccess access) {
        this.nodes = nodes; this.authorization = authorization; this.provenance = provenance;
        this.routes = routes; this.signatures = signatures; this.http = http;
        this.tokens = tokens; this.json = json; this.access = access;
    }

    Reply request(ToolCallContext context, Node node, HttpMethod method, String path,
                  Map<String, String> query, Object body, boolean protectedResource, MediaType accept) {
        requireAccess(context, node);
        NodeInfo info = nodes.findNodeById(node.nodeId());
        if (info == null) throw new NodeToolException(404, "Registered node not found");
        String base = routes.resolveUpstreamBaseUrl(info).orElseGet(() -> {
            String url = info.getServiceUrl();
            if (url != null && url.startsWith("https://")) return url;
            throw new NodeToolException(403, "No trusted route to node");
        });
        String nodeToken = protectedResource ? nodeToken(context, node, info, base) : null;
        return exchange(context, node, info, base, method, path, query, body, nodeToken, accept);
    }

    void requireAccess(ToolCallContext context, Node node) {
        if (context == null || node == null) throw new IllegalArgumentException("Caller context and node are required");
        access.requireProjectNode(context.authentication(), node.projectId(), node.nodeId());
    }

    private String nodeToken(ToolCallContext context, Node node, NodeInfo info, String base) {
        String central = context.userToken();
        if (central == null || !tokens.isUserAccessToken(central)
                || !context.authentication().getName().equals(tokens.getUsernameFromToken(central))) {
            throw new AuthenticationCredentialsNotFoundException("Matching central user credentials are required");
        }
        String key = node.nodeId() + "|" + base;
        synchronized (context.nodeTokens()) {
            String cached = context.nodeTokens().get(key);
            if (cached != null) return cached;
            if (context.nodeTokens().size() >= 16) throw new NodeToolException(429, "Too many nodes in this tool context");
            if (context.kerberosTgt() == null || context.kerberosTgt().isBlank()) {
                throw new AuthenticationCredentialsNotFoundException("A Kerberos session is required");
            }
            Map<String, Object> ticket = authorization.getServiceToken(node.nodeId(), context.kerberosTgt());
            if (!(ticket.get("token") instanceof String serviceTicket) || serviceTicket.isBlank()) {
                throw new NodeToolException(502, "Node authorization failed");
            }
            Reply reply = exchange(context, node, info, base, HttpMethod.POST, "/node/validate", Map.of(),
                    Map.of("kerberosToken", serviceTicket), central, MediaType.APPLICATION_JSON);
            String jwt = reply.json(json).path("jwtNodeToken").asText("");
            if (jwt.isBlank() || "Unauthorized".equals(jwt)) throw new NodeToolException(401, "Node authorization failed");
            provenance.recordUserNodeAccess(node.projectId(), node.nodeId(), info.getName(), context.authentication());
            context.nodeTokens().put(key, jwt);
            return jwt;
        }
    }

    private Reply exchange(ToolCallContext context, Node node, NodeInfo info, String base, HttpMethod method,
                           String path, Map<String, String> query, Object body, String bearer, MediaType accept) {
        if (!path.startsWith("/") || path.contains("..") || path.contains("?") || path.contains("#")) {
            throw new IllegalArgumentException("Invalid node-relative operation path");
        }
        var uri = UriComponentsBuilder.fromUriString(base.replaceAll("/+$", "") + "/taniwha" + path);
        Map<String, Object> variables = new java.util.LinkedHashMap<>();
        query.forEach((name, value) -> {
            String parameter = "q" + variables.size();
            uri.queryParam(name, "{" + parameter + "}"); variables.put(parameter, value);
        });
        URI target = uri.encode().buildAndExpand(variables).toUri();
        byte[] bytes;
        try { bytes = body == null ? new byte[0] : body instanceof String text
                ? text.getBytes(StandardCharsets.UTF_8) : json.writeValueAsBytes(body); }
        catch (Exception e) { throw new IllegalArgumentException("Invalid node request document", e); }
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(java.util.List.of(accept));
        headers.setContentType(body instanceof String ? MediaType.TEXT_PLAIN : MediaType.APPLICATION_JSON);
        if (bearer != null) headers.setBearerAuth(bearer);
        var secret = routes.resolveSharedSecret(info);
        if ("http".equalsIgnoreCase(target.getScheme()) && (secret.isEmpty() || secret.get().length() < 32)) {
            throw new NodeToolException(403, "A strong trusted-node secret is required for HTTP");
        }
        var signed = signatures.signRequestIfNeeded(method, target, headers, bytes, secret).orElse(null);
        try {
            ResponseEntity<byte[]> response = http.getNodeProxyRestTemplate().exchange(target, method,
                    new HttpEntity<>(bytes.length == 0 ? null : bytes, headers), byte[].class);
            Reply reply = verified(response.getStatusCode(), response.getHeaders(), response.getBody(), signed);
            if (!response.getStatusCode().is2xxSuccessful()) throw new NodeToolException(reply.status(), "Node operation was rejected");
            return reply;
        } catch (HttpStatusCodeException e) {
            verified(e.getStatusCode(), e.getResponseHeaders(), e.getResponseBodyAsByteArray(), signed);
            if (e.getStatusCode().value() == 401) context.nodeTokens().clear();
            // Never relay node error bodies, which may contain local paths or patient information.
            throw new NodeToolException(e.getStatusCode().value(), "Node operation was rejected");
        } catch (RestClientException e) {
            throw new NodeToolException(502, "Node is unreachable");
        }
    }

    private Reply verified(HttpStatusCode status, HttpHeaders headers, byte[] body,
                           TrustedNodeSignatureService.SignedRequestContext signed) {
        byte[] data = body == null ? new byte[0] : body;
        if (!signatures.verifyResponseIfNeeded(signed, status, headers == null ? new HttpHeaders() : headers, data)) {
            throw new NodeToolException(502, "Invalid node response signature");
        }
        if (status.is3xxRedirection()) throw new NodeToolException(502, "Node redirects are not followed");
        if (data.length > 16_000_000) throw new NodeToolException(502, "Node response exceeds the tool output limit");
        MediaType type = headers == null ? null : headers.getContentType();
        return new Reply(status.value(), type == null ? "application/octet-stream" : type.toString(), data);
    }

    record Reply(int status, String mediaType, byte[] content) {
        String text() { return new String(content, StandardCharsets.UTF_8); }
        JsonNode json(ObjectMapper mapper) {
            try { return content.length == 0 ? mapper.nullNode() : mapper.readTree(content); }
            catch (Exception e) { throw new NodeToolException(502, "Node returned invalid JSON"); }
        }
    }

    public static final class NodeToolException extends RuntimeException {
        private final int status;
        public NodeToolException(int status, String message) { super(message); this.status = status; }
        public int status() { return status; }
    }
}
