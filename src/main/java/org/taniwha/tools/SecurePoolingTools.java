package org.taniwha.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.taniwha.dto.SecurePoolParticipant;
import org.taniwha.service.SecurePoolParticipantService;
import org.taniwha.tools.dto.NodeToolContracts.Node;
import org.taniwha.tools.dto.SecurePoolingContracts.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;

/** Fixed relay of the existing node protocol; no private rows or unmasked contributions are retrieved. */
@Component
public class SecurePoolingTools implements ToolProvider {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(SecurePoolingTools.class);
    private final NodeToolClient client;
    private final SecurePoolParticipantService registry;
    private final ObjectMapper json;

    public SecurePoolingTools(NodeToolClient client, SecurePoolParticipantService registry, ObjectMapper json) {
        this.client=client; this.registry=registry; this.json=json;
    }

    @ToolOperation(name="datasets.secure_pool", description="Run the existing full-participation masked pooling protocol on 2 to 16 registered nodes. Requires host approval and may spend node privacy budgets. Returns released noisy histograms, never individual contributions. No partial result is released when a participant fails.",
            effect=ToolOperation.Effect.START_PROCESSING, permission=ToolOperation.Permission.NODE_ACCESS)
    public Result pool(ToolCallContext context, Request request) throws Exception {
        var nodes = request.scopedNodes();
        for (var node : nodes) client.requireAccess(context,node);
        context.requireApproval("datasets.secure_pool",request);
        var participants=registry.participants(nodes.stream().map(Node::nodeId).toList());
        // Verify all node credentials before any round can spend privacy budget.
        for (var node : nodes) client.request(context,node,HttpMethod.GET,"/node/health",Map.of(),null,true,MediaType.TEXT_PLAIN);
        String session=UUID.nameUUIDFromBytes((context.authentication().getName()+"\n"+context.invocationId()).getBytes(StandardCharsets.UTF_8)).toString();
        var sources=request.sources().stream().map(s->new WireSource(s.node().nodeId(),s.fileName(),s.filters()==null?Map.of():s.filters().wire())).toList();
        String manifest=json.writeValueAsString(new Manifest(session,System.currentTimeMillis(),participants,sources,request.features()));
        if (manifest.length()>500_000) throw new IllegalArgumentException("Secure pooling manifest exceeds the node limit");
        String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(manifest.getBytes(StandardCharsets.UTF_8)));
        var attempted=new ArrayList<Node>();
        try {
            var offers=new ArrayList<Envelope>();
            for (var node : nodes) {
                attempted.add(node);
                var envelope=post(context,node,"prepare",new Prepare(manifest,node.nodeId()),Envelope.class);
                verify(envelope,participants,node.nodeId(),hash);
                offers.add(envelope);
            }
            var contributions=new ArrayList<Envelope>();
            for (var node : nodes) {
                var envelope=post(context,node,"mask",new Round(session,offers),Envelope.class);
                verify(envelope,participants,node.nodeId(),hash);
                contributions.add(envelope);
            }
            Result result=post(context,nodes.get(0),"finish",new Finish(session,offers,contributions),Result.class);
            validateResult(result,hash,participants,request);
            return result;
        } catch (RuntimeException failure) {
            if (failure instanceof ToolException known && known.error().outcome()==ToolError.Outcome.UNKNOWN) throw known;
            throw new ToolException(ToolError.Code.OUTCOME_UNKNOWN,
                    "Secure pooling did not complete; participant privacy budgets may have been spent. Reconcile before another request",
                    ToolError.Retry.RECONCILE_FIRST,ToolError.Outcome.UNKNOWN);
        } finally {
            for (var node : attempted) try {
                client.request(context,node,HttpMethod.DELETE,"/api/data/securePool/"+session,Map.of(),null,true,MediaType.ALL);
            } catch (RuntimeException cleanup) {
                // Sessions also expire node-side; cleanup failure must not discard a released aggregate.
                log.warn("Secure pooling session cleanup failed node={} session={}",node.nodeId(),session);
            }
        }
    }

    private <T> T post(ToolCallContext context, Node node, String operation, Object body, Class<T> type) {
        var reply=client.request(context,node,HttpMethod.POST,"/api/data/securePool/"+operation,Map.of(),body,true,MediaType.APPLICATION_JSON);
        try { return json.treeToValue(reply.json(json),type); }
        catch (Exception malformed) { throw invalid(); }
    }

    private void verify(Envelope envelope,List<SecurePoolParticipant> participants,String expectedNode,String hash) {
        try {
            if (envelope==null || envelope.payload()==null || envelope.payload().length()>2_000_000
                    || envelope.signature()==null || envelope.signature().length()>4096) throw invalid();
            var participant=participants.stream().filter(p->p.nodeId().equals(expectedNode)).findFirst().orElseThrow();
            var signature=Signature.getInstance("SHA256withRSA");
            signature.initVerify(KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(participant.publicKey()))));
            signature.update(envelope.payload().getBytes(StandardCharsets.UTF_8));
            var payload=json.readTree(envelope.payload());
            if (!signature.verify(Base64.getDecoder().decode(envelope.signature()))
                    || !expectedNode.equals(payload.path("nodeId").asText()) || !hash.equals(payload.path("manifestHash").asText())) throw invalid();
        } catch (Exception failure) { throw invalid(); }
    }

    private static void validateResult(Result result,String hash,List<SecurePoolParticipant> participants,Request request) {
        var ids=participants.stream().map(SecurePoolParticipant::nodeId).toList();
        var expected=request.features().stream().map(Feature::id).collect(java.util.stream.Collectors.toSet());
        if (result==null || !"pairwise-masked-v1".equals(result.protocol()) || !hash.equals(result.manifestHash())
                || !ids.equals(result.participants()) || !Double.isFinite(result.rowEpsilon()) || result.rowEpsilon()<=0
                || result.features()==null || result.unavailable()==null) throw invalid();
        var found=new HashSet<>(result.features().keySet());
        if (!Collections.disjoint(found,result.unavailable().keySet())) throw invalid();
        found.addAll(result.unavailable().keySet());
        if (!found.equals(expected)) throw invalid();
        for (var entry:result.features().entrySet()) {
            var histogram=entry.getValue();
            if (histogram==null || histogram.domain()==null || histogram.counts()==null
                    || histogram.noiseVariance()==null || !Double.isFinite(histogram.noiseVariance()) || histogram.noiseVariance()<=0) throw invalid();
            var domain=histogram.domain();
            var expectedType=request.features().stream().filter(f->f.id().equals(entry.getKey())).findFirst().orElseThrow().type();
            if(domain.type()!=expectedType || (domain.categories()==null)==(domain.boundaries()==null)
                    || (domain.type()==FeatureType.categorical)!=(domain.categories()!=null)) throw invalid();
            int cells=domain.categories()!=null?domain.categories().size()+2:domain.boundaries()!=null?domain.boundaries().size():-1;
            if (cells<2 || cells>130 || histogram.counts().size()!=cells || histogram.counts().stream().anyMatch(Objects::isNull)) throw invalid();
            if(histogram.counts().stream().anyMatch(count->count < -1_000_000_000L || count > 1_000_000_000L)) throw invalid();
            if(domain.categories()!=null) {
                if(domain.categories().isEmpty() || domain.categories().size()>128
                        || domain.categories().stream().anyMatch(value->value==null || value.isBlank() || value.length()>160)
                        || new HashSet<>(domain.categories()).size()!=domain.categories().size()) throw invalid();
            } else {
                if(domain.boundaries().size()>129) throw invalid();
                double previous=Double.NEGATIVE_INFINITY;
                for(var boundary:domain.boundaries()) {
                    if(boundary==null || !Double.isFinite(boundary) || Math.abs(boundary)>1e9 || boundary<=previous) throw invalid();
                    previous=boundary;
                }
                if(domain.values()!=null) {
                    if(domain.values().size()!=domain.boundaries().size()-1) throw invalid();
                    for(int i=0;i<domain.values().size();i++) {
                        var value=domain.values().get(i);
                        if(value==null || !Double.isFinite(value) || value<domain.boundaries().get(i) || value>domain.boundaries().get(i+1)) throw invalid();
                    }
                }
            }
            if(histogram.noiseComponents()!=null && (histogram.noiseComponents().isEmpty() || histogram.noiseComponents().size()>1024
                    || histogram.noiseComponents().stream().anyMatch(value->value==null || !Double.isFinite(value) || value<=0)
                    || Math.abs(histogram.noiseComponents().stream().mapToDouble(Double::doubleValue).sum()-histogram.noiseVariance())
                    >1e-9*Math.max(1,histogram.noiseVariance()))) throw invalid();
        }
        if(result.unavailable().values().stream().anyMatch(value->value==null || value.length()>500)) throw invalid();
    }

    private static ToolException invalid() { return new ToolException(ToolError.Code.INVALID_DEPENDENCY_RESPONSE,
            "A secure pooling peer returned an invalid response; reconcile privacy budget before another request",
            ToolError.Retry.RECONCILE_FIRST,ToolError.Outcome.UNKNOWN); }

    record Manifest(String sessionId,long createdAt,List<SecurePoolParticipant> participants,List<WireSource> sources,List<Feature> features) { }
    record WireSource(String nodeId,String fileName,Map<String,Object> filters) { }
    record Prepare(String manifest,String nodeId) { }
    record Envelope(String payload,String signature) { }
    record Round(String sessionId,List<Envelope> offers) { }
    record Finish(String sessionId,List<Envelope> offers,List<Envelope> contributions) { }
}
