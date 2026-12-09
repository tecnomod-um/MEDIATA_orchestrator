package org.taniwha.model;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import java.time.Instant;
import java.util.List;

@Data
@Document("cleaning_batches")
public class CleaningBatch {
    @Id private String id;
    private String owner;
    private String requestHash;
    private String state;
    private String leaseOwner;
    private Instant leaseUntil = Instant.EPOCH;
    private Instant createdAt;
    private Instant updatedAt;
    private int recoveryFailures;
    private List<Participant> participants;
    public record FilePlan(String name, String sourceVersion, String optionsJson) { }
    public record Participant(String nodeId, String origin, String state, List<FilePlan> files) { }
}
