package org.taniwha.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.taniwha.config.RestTemplateConfig;
import org.taniwha.config.TrustedNodeProxyConfig;
import org.taniwha.model.CleaningBatch;
import org.taniwha.model.NodeInfo;
import org.taniwha.util.JwtTokenUtil;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

@Component
public class CleaningParticipantClient {
    private final NodeService nodes;
    private final TrustedNodeProxyConfig routes;
    private final TrustedNodeSignatureService signatures;
    private final RestTemplateConfig clients;
    private final JwtTokenUtil tokens;
    private final ObjectMapper json;
    public CleaningParticipantClient(NodeService nodes, TrustedNodeProxyConfig routes, TrustedNodeSignatureService signatures,
                                     RestTemplateConfig clients, JwtTokenUtil tokens, ObjectMapper json) {
        this.nodes=nodes; this.routes=routes; this.signatures=signatures; this.clients=clients; this.tokens=tokens; this.json=json;
    }
    public String phase(CleaningBatch batch, CleaningBatch.Participant participant, String action) throws Exception {
        NodeInfo node=nodes.findNodeById(participant.nodeId());
        if (node==null || !participant.origin().equals(node.getServiceUrl())) throw new IllegalStateException("Participant identity changed; recovery is waiting for reconciliation.");
        String base=routes.resolveUpstreamBaseUrl(node).orElseThrow(()->new IllegalStateException("Untrusted cleaning participant."));
        URI origin=URI.create(base);
        if (origin.getUserInfo()!=null || origin.getFragment()!=null || !(origin.getScheme().equalsIgnoreCase("https")
                || origin.getScheme().equalsIgnoreCase("http") && routes.resolveSharedSecret(node).filter(secret->secret.length()>=32).isPresent()))
            throw new IllegalStateException("A secure participant route is required.");
        var body=json.createObjectNode();
        if (action.equals("prepare")) {
            var files=body.putArray("files");
            for (var file:participant.files()) {
                var item=files.addObject(); item.put("name",file.name()); item.put("sourceVersion",file.sourceVersion());
                item.set("options",json.readTree(file.optionsJson()));
            }
        }
        byte[] bytes=json.writeValueAsBytes(body);
        String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        var headers=new HttpHeaders(); headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(tokens.generateCleaningTransactionToken(batch.getOwner(),participant.origin(),batch.getId(),action,hash));
        URI target=URI.create(base.replaceAll("/+$","")+"/taniwha/api/files/clean/transactions/"+batch.getId()+"/"+action);
        var signed=signatures.signRequestIfNeeded(HttpMethod.POST,target,headers,bytes,routes.resolveSharedSecret(node));
        try {
            var reply=clients.getNodeProxyRestTemplate().exchange(target,HttpMethod.POST,new HttpEntity<>(bytes,headers),byte[].class);
            if (!signatures.verifyResponseIfNeeded(signed.orElse(null),reply.getStatusCode(),reply.getHeaders(),reply.getBody()))
                throw new IllegalStateException("Invalid participant response signature.");
            if (reply.getBody()==null || reply.getBody().length>65536) throw new IllegalStateException("Invalid participant response.");
            var response=json.readTree(reply.getBody());
            if (!batch.getId().equals(response.path("transactionId").asText()) || !response.path("state").isTextual())
                throw new IllegalStateException("Invalid participant transaction identity.");
            return response.path("state").asText();
        } catch (HttpStatusCodeException failed) {
            if (!signatures.verifyResponseIfNeeded(signed.orElse(null),failed.getStatusCode(),failed.getResponseHeaders(),failed.getResponseBodyAsByteArray()))
                throw new IllegalStateException("Invalid participant error signature.");
            throw new IllegalStateException("Cleaning participant rejected the " + action + " phase (HTTP " + failed.getStatusCode().value() + ").");
        }
    }
}
