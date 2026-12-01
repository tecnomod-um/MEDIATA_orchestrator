package org.taniwha.dto;

import java.util.List;

public record ProjectSummaryDTO(String id, String name, String description, List<String> nodeIds) {
    public ProjectSummaryDTO {
        nodeIds = List.copyOf(nodeIds);
    }
}
