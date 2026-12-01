package org.taniwha.tools;

import org.taniwha.tools.state.ToolInvocationStore;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

final class MemoryInvocationStore implements ToolInvocationStore {
    final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
    public Claim claim(String caller, String operation, String id, String fingerprint) {
        String key = ToolFingerprint.input(java.util.List.of(caller, operation, id));
        Entry entry = new Entry(key, fingerprint, State.RUNNING, null, null, Instant.now());
        Entry existing = entries.putIfAbsent(key, entry);
        return new Claim(existing == null, existing == null ? entry : existing);
    }
    public void complete(String key, String result) {
        entries.compute(key, (k, e) -> new Entry(key, e.fingerprint(), State.SUCCEEDED, result, null, e.startedAt()));
    }
    public void fail(String key, ToolError error) {
        entries.compute(key, (k, e) -> new Entry(key, e.fingerprint(), error.outcome() == ToolError.Outcome.UNKNOWN ? State.UNKNOWN : State.FAILED,
                null, error, e.startedAt()));
    }
}
