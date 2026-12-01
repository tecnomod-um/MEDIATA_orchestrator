package org.taniwha.tools.state;

import org.taniwha.tools.ToolError;
import java.time.Instant;

public interface ToolInvocationStore {
    enum State { RUNNING, SUCCEEDED, FAILED, UNKNOWN }
    record Entry(String key, String fingerprint, State state, String resultJson, ToolError error, Instant startedAt) { }
    record Claim(boolean acquired, Entry entry) { }
    Claim claim(String caller, String operation, String invocationId, String fingerprint);
    void complete(String key, String resultJson);
    void fail(String key, ToolError error);
}
