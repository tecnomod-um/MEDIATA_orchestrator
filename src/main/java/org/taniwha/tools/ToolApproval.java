package org.taniwha.tools;

import java.time.Instant;

/** Host-issued approval of one caller, invocation, contract version and exact input. */
public record ToolApproval(String caller, String invocationId, String operation, int version,
                           String inputFingerprint, Instant expiresAt) {
    public ToolApproval {
        if (caller == null || caller.isBlank()
                || invocationId == null || !invocationId.matches("[A-Za-z0-9_-]{1,128}")
                || operation == null || operation.isBlank() || version < 1
                || inputFingerprint == null || !inputFingerprint.matches("[a-f0-9]{64}")
                || expiresAt == null || expiresAt.isAfter(Instant.now().plusSeconds(600))) {
            throw new IllegalArgumentException("Invalid tool approval");
        }
    }
}
