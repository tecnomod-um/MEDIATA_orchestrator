package org.taniwha.tools.state;

import org.taniwha.tools.dto.NodeToolContracts.JobKind;
import java.time.Instant;

public interface ToolJobStore {
    enum ResultState { NONE, FETCHING, COMPLETE, UNKNOWN }
    record Job(String caller, String nodeId, JobKind kind, String jobId, ResultState resultState,
               String resultJson, Instant fetchingSince) { }
    void remember(String caller, String nodeId, JobKind kind, String jobId);
    Job find(String caller, String nodeId, JobKind kind, String jobId);
    boolean claimResult(Job job);
    void completeResult(Job job, String resultJson);
    void uncertainResult(Job job);
}
