package org.taniwha.tools;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.taniwha.tools.dto.NodeToolContracts.*;

import java.util.List;
import java.util.Map;

@Component
public class NodeFileTools implements ToolProvider {
    private final NodeToolClient client;
    private final ObjectMapper json;
    private final ToolAccess access;
    public NodeFileTools(NodeToolClient client, ObjectMapper json, ToolAccess access) { this.client = client; this.json = json; this.access = access; }

    @ToolOperation(name = "node_files.list", description = "List file names, sizes and timestamps in a managed node category; does not retrieve file contents.", permission = ToolOperation.Permission.NODE_ACCESS)
    public List<FileInfo> list(ToolCallContext context, FilesQuery request) {
        var reply = client.request(context, request.node(), HttpMethod.GET, "/api/files",
                Map.of("category", request.category().name()), null, true, MediaType.APPLICATION_JSON);
        return json.convertValue(reply.json(json), new TypeReference<List<FileInfo>>() { });
    }

    @ToolOperation(name = "node_files.read_elements", description = "Read a dataset element metadata CSV. This operation cannot read datasets or transformed records.", permission = ToolOperation.Permission.NODE_ACCESS)
    public MetadataDocument readElements(ToolCallContext context, FileQuery request) {
        if (request.category() != Category.DATASET_ELEMENTS) throw new IllegalArgumentException("Only element metadata can be read");
        var reply = client.request(context, request.node(), HttpMethod.GET, "/api/files/dataset_elements/" + request.name(),
                Map.of(), null, true, MediaType.TEXT_PLAIN);
        return new MetadataDocument(reply.mediaType(), reply.text());
    }

    @ToolOperation(name = "node_files.save_elements", description = "Save variable/domain metadata at the node; requires explicit host approval.", effect = ToolOperation.Effect.WRITE, permission = ToolOperation.Permission.NODE_ACCESS)
    public FileChange saveElements(ToolCallContext context, ElementDocument request) {
        approve(context, request.node(), "node_files.save_elements", request);
        client.request(context, request.node(), HttpMethod.POST, "/api/files/save_dataset_elements",
                Map.of("fileName", request.fileName()), request.csvData(), true, MediaType.TEXT_PLAIN);
        String stored = storedName(request.fileName()).replaceFirst("(?i)\\.(csv|xlsx)$", "") + "_elements.csv";
        return new FileChange(true, stored);
    }

    @ToolOperation(name = "node_files.rename", description = "Rename a managed node file; requires explicit host approval.", effect = ToolOperation.Effect.WRITE, permission = ToolOperation.Permission.NODE_ACCESS)
    public FileChange rename(ToolCallContext context, RenameFile request) {
        approve(context, request.node(), "node_files.rename", request);
        client.request(context, request.node(), HttpMethod.POST, "/api/files/rename",
                Map.of("category", request.category().name(), "from", request.from(), "to", request.to()), null, true, MediaType.ALL);
        return new FileChange(true, storedName(request.to()));
    }

    @ToolOperation(name = "node_files.delete", description = "Delete a managed node file; requires explicit host approval.", effect = ToolOperation.Effect.WRITE, permission = ToolOperation.Permission.NODE_ACCESS)
    public OperationResult delete(ToolCallContext context, FileQuery request) {
        approve(context, request.node(), "node_files.delete", request);
        client.request(context, request.node(), HttpMethod.DELETE, "/api/files",
                Map.of("category", request.category().name(), "name", request.name()), null, true, MediaType.ALL);
        return new OperationResult(true, "File deleted");
    }

    @ToolOperation(name = "node_files.shareability", description = "Change dataset download policy; administrator, node access and explicit host approval required. Does not download any records.", effect = ToolOperation.Effect.WRITE, permission = ToolOperation.Permission.ADMIN)
    public MetadataDocument shareability(ToolCallContext context, Shareability request) {
        client.requireAccess(context, request.node()); access.requireAdmin(context.authentication());
        context.requireApproval("node_files.shareability", request);
        var reply = client.request(context, request.node(), HttpMethod.POST, "/api/files/datasets/shareability", Map.of(),
                Map.of("fileName", request.fileName(), "downloadable", request.downloadable()), true, MediaType.APPLICATION_JSON);
        return new MetadataDocument(reply.mediaType(), reply.text());
    }

    private void approve(ToolCallContext context, Node node, String operation, Object input) {
        client.requireAccess(context, node); context.requireApproval(operation, input);
    }

    // The existing node API normalizes destination names but returns only a success message.
    private static String storedName(String requested) {
        return requested.replaceAll("[^a-zA-Z0-9._-]", "_");
    }
}
