package org.taniwha.tools;

import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.taniwha.tools.dto.NodeToolContracts.*;
import org.taniwha.model.NodeMetadata;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Map;

@Component
public class NodeMetadataTools implements ToolProvider {
    private final NodeToolClient client;
    private final ObjectMapper json;
    public NodeMetadataTools(NodeToolClient client, ObjectMapper json) { this.client = client; this.json = json; }

    @ToolOperation(name = "nodes.metadata", description = "Read formatted DCAT metadata through the verified node transport. Missing or unreachable nodes are reported as errors, not empty datasets.", permission = ToolOperation.Permission.NODE_ACCESS)
    public NodeMetadata metadata(ToolCallContext context, Node request) {
        var result = client.request(context, request, HttpMethod.GET, "/node/metadata", Map.of(), null, false, MediaType.APPLICATION_JSON);
        return json.convertValue(result.json(json), NodeMetadata.class);
    }

    @ToolOperation(name = "nodes.health", description = "Contact the registered node health endpoint through its trusted route; does not assert dataset or FDP availability.", permission = ToolOperation.Permission.NODE_ACCESS)
    public String health(ToolCallContext context, Node request) {
        return client.request(context, request, HttpMethod.GET, "/node/health", Map.of(), null, false, MediaType.TEXT_PLAIN).text();
    }

    @ToolOperation(name = "nodes.connect", description = "Authorize this caller at the node using host-held Kerberos credentials and verify reachability; returns no credentials.", effect = ToolOperation.Effect.COMPUTE, permission = ToolOperation.Permission.NODE_ACCESS)
    public String connect(ToolCallContext context, Node request) {
        client.request(context, request, HttpMethod.GET, "/node/health", Map.of(), null, true, MediaType.TEXT_PLAIN);
        return "Node connection authorized";
    }

    @ToolOperation(name = "nodes.fdp_metadata", description = "Read FDP root, catalog, dataset, distribution, profile, schema, shape, access instructions or mapping specification; never downloads dataset records.", permission = ToolOperation.Permission.NODE_ACCESS)
    public MetadataDocument fdp(ToolCallContext context, FdpQuery request) {
        if (request == null) throw new IllegalArgumentException("FDP query is required");
        String id = request.resourceId();
        String suffix = switch (request.resource()) {
            case ROOT -> "";
            case CATALOGS -> "/catalog";
            case CATALOG -> "/catalog/" + id;
            case DATASETS -> "/catalog/" + id + "/dataset";
            case DATASET -> "/dataset/" + id;
            case DISTRIBUTIONS -> "/dataset/" + id + "/distribution";
            case DISTRIBUTION -> "/distribution/" + id;
            case PROFILE -> "/profile/" + id;
            case METADATA_SCHEMA -> "/metadata-schemas/" + id;
            case SPEC -> "/spec";
            case CATALOG_SPEC -> "/catalog/" + id + "/spec";
            case DATASET_SPEC -> "/dataset/" + id + "/spec";
            case DISTRIBUTION_SPEC -> "/distribution/" + id + "/spec";
            case SHAPE -> "/shapes/" + id;
            case ACCESS -> "/access/" + id;
            case MAPPING_SPEC -> "/mapping-spec/" + id;
        };
        MediaType accept = request.resource() == FdpResource.MAPPING_SPEC || request.resource() == FdpResource.ACCESS
                ? MediaType.APPLICATION_JSON : MediaType.parseMediaType("text/turtle");
        var result = client.request(context, request.node(), HttpMethod.GET, "/fdp" + suffix, Map.of(), null, false, accept);
        return new MetadataDocument(result.mediaType(), result.text());
    }

    @ToolOperation(name = "nodes.dcat_raw", description = "Read the node's raw DCAT metadata, not dataset rows.", permission = ToolOperation.Permission.NODE_ACCESS)
    public MetadataDocument dcat(ToolCallContext context, Node request) {
        var result = client.request(context, request, HttpMethod.GET, "/api/files/metadata/dcat", Map.of(), null, true, MediaType.TEXT_PLAIN);
        return new MetadataDocument(result.mediaType(), result.text());
    }

    @ToolOperation(name = "nodes.fdp_publish", description = "Publish the current node catalog to its bundled FDP; requires an explicit host grant.", effect = ToolOperation.Effect.WRITE, permission = ToolOperation.Permission.NODE_ACCESS)
    public MetadataDocument publish(ToolCallContext context, Node request) {
        client.requireAccess(context, request);
        context.requireApproval("nodes.fdp_publish", request);
        var result = client.request(context, request, HttpMethod.POST, "/api/fairdatapoint/sync", Map.of(), null, true, MediaType.APPLICATION_JSON);
        return new MetadataDocument(result.mediaType(), result.text());
    }
}
