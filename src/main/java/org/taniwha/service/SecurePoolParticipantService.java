package org.taniwha.service;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.taniwha.dto.SecurePoolParticipant;
import java.util.*;

/** Resolve the authoritative participant roster without exposing keys supplied by callers. */
@Service
public class SecurePoolParticipantService {
    private final NodeService nodes;
    public SecurePoolParticipantService(NodeService nodes) { this.nodes = nodes; }

    public List<SecurePoolParticipant> participants(List<String> ids) {
        if (ids == null || ids.size() < 2 || ids.size() > 16 || ids.stream().anyMatch(Objects::isNull)
                || new HashSet<>(ids).size() != ids.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Two to sixteen distinct nodes are required");
        }
        var result = new ArrayList<SecurePoolParticipant>();
        var keys = new HashSet<String>();
        for (String id : ids.stream().sorted().toList()) {
            var node = nodes.findNodeById(id);
            if (node == null || !Boolean.TRUE.equals(node.getActive()) || node.getPublicKey() == null
                    || node.getPublicKey().isBlank() || !keys.add(node.getPublicKey())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Node identities must be active and distinct");
            }
            result.add(new SecurePoolParticipant(id, node.getPublicKey()));
        }
        return List.copyOf(result);
    }
}
