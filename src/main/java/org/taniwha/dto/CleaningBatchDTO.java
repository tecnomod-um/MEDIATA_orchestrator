package org.taniwha.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

public final class CleaningBatchDTO {
    private CleaningBatchDTO() { }
    public record File(String nodeId, String name, String sourceVersion, JsonNode options) { }
    public record Start(String requestId, List<File> files) { }
    public record View(String transactionId, String state, int completedParticipants, int totalParticipants, String message) { }
}
