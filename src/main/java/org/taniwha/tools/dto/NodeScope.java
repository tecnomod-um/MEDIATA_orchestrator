package org.taniwha.tools.dto;

import java.util.List;
import org.taniwha.tools.dto.NodeToolContracts.Node;

/** Explicit authorization scope, including every participant of multi-node requests. */
public interface NodeScope {
    List<Node> scopedNodes();

    interface Single extends NodeScope {
        Node node();
        default List<Node> scopedNodes() { return List.of(node()); }
    }
}
