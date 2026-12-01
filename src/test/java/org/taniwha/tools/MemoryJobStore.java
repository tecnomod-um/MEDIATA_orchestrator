package org.taniwha.tools;

import org.taniwha.tools.state.ToolJobStore;
import org.taniwha.tools.dto.NodeToolContracts.JobKind;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

final class MemoryJobStore implements ToolJobStore {
    private record Key(String caller, String node, JobKind kind, String id) { }
    private final ConcurrentHashMap<Key, Job> jobs = new ConcurrentHashMap<>();
    public void remember(String caller, String node, JobKind kind, String id) {
        jobs.put(new Key(caller, node, kind, id), new Job(caller, node, kind, id, ResultState.NONE, null, null));
    }
    public Job find(String caller, String node, JobKind kind, String id) { return jobs.get(new Key(caller, node, kind, id)); }
    public synchronized boolean claimResult(Job job) {
        Key key = key(job); Job current = jobs.get(key);
        if (current.resultState() != ResultState.NONE) return false;
        jobs.put(key, new Job(job.caller(), job.nodeId(), job.kind(), job.jobId(), ResultState.FETCHING, null, Instant.now())); return true;
    }
    public void completeResult(Job job, String result) { set(job, ResultState.COMPLETE, result); }
    public void uncertainResult(Job job) { set(job, ResultState.UNKNOWN, null); }
    private void set(Job job, ResultState state, String result) {
        jobs.put(key(job), new Job(job.caller(), job.nodeId(), job.kind(), job.jobId(), state, result, job.fetchingSince()));
    }
    private static Key key(Job job) { return new Key(job.caller(), job.nodeId(), job.kind(), job.jobId()); }
}
