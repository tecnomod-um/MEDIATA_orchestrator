package org.taniwha.tools;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;

import java.util.Set;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Host-only credentials and per-invocation grants; never deserialize this from tool arguments. */
@JsonIgnoreType
public final class ToolCallContext {
    private final Authentication authentication;
    private final String userToken;
    private final String kerberosTgt;
    private final Set<ToolApproval> approvals;
    private final String invocationId;
    private final ConcurrentHashMap<String, String> nodeTokens;

    public ToolCallContext(Authentication authentication, String userToken, String kerberosTgt,
                           Set<ToolApproval> approvals) {
        this(authentication, userToken, kerberosTgt, UUID.randomUUID().toString(), approvals, new ConcurrentHashMap<>());
    }

    public ToolCallContext(Authentication authentication, String userToken, String kerberosTgt,
                           String invocationId, Set<ToolApproval> approvals) {
        this(authentication, userToken, kerberosTgt, invocationId, approvals, new ConcurrentHashMap<>());
    }

    private ToolCallContext(Authentication authentication, String userToken, String kerberosTgt,
                            String invocationId, Set<ToolApproval> approvals, ConcurrentHashMap<String, String> nodeTokens) {
        if (invocationId == null || !invocationId.matches("[A-Za-z0-9_-]{1,128}")) throw new IllegalArgumentException("Invalid invocation ID");
        this.authentication = authentication;
        this.userToken = userToken;
        this.kerberosTgt = kerberosTgt;
        this.approvals = Set.copyOf(approvals);
        this.invocationId = invocationId;
        this.nodeTokens = nodeTokens;
    }

    public static ToolCallContext readOnly(Authentication authentication) {
        return new ToolCallContext(authentication, null, null, Set.of());
    }

    public Authentication authentication() { return authentication; }
    public String invocationId() { return invocationId; }
    String userToken() { return userToken; }
    String kerberosTgt() { return kerberosTgt; }
    ConcurrentHashMap<String, String> nodeTokens() { return nodeTokens; }

    public ToolCallContext withApproval(String operation, Object input, Duration validity) {
        return withApproval(operation, 1, input, validity);
    }

    public ToolCallContext withApproval(String operation, int version, Object input, Duration validity) {
        if (authentication == null || validity == null || validity.isNegative() || validity.isZero()
                || validity.compareTo(Duration.ofMinutes(10)) > 0) throw new IllegalArgumentException("Approval validity must be between zero and ten minutes");
        var granted = new HashSet<>(approvals);
        granted.add(new ToolApproval(authentication.getName(), invocationId, operation, version,
                ToolFingerprint.input(input), Instant.now().plus(validity)));
        return new ToolCallContext(authentication, userToken, kerberosTgt, invocationId, granted, nodeTokens);
    }

    public void requireApproval(String operation, Object input) { requireApproval(operation, 1, input); }

    public void requireApproval(String operation, int version, Object input) {
        String fingerprint = ToolFingerprint.input(input);
        boolean approved = authentication != null && approvals.stream().anyMatch(grant ->
                authentication.getName().equals(grant.caller()) && invocationId.equals(grant.invocationId())
                && operation.equals(grant.operation()) && version == grant.version()
                && fingerprint.equals(grant.inputFingerprint()) && grant.expiresAt().isAfter(Instant.now()));
        if (!approved) {
            throw new AccessDeniedException("A current approval of this exact tool request is required");
        }
    }
}
