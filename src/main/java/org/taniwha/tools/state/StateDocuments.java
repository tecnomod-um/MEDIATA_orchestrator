package org.taniwha.tools.state;

import org.taniwha.tools.ToolError;
import org.taniwha.tools.ToolException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

final class StateDocuments {
    private StateDocuments() { }
    static String key(String... parts) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
                digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array()); digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    static void checkResultSize(String value) {
        if (value.getBytes(StandardCharsets.UTF_8).length > 8_000_000) throw unknown();
    }
    static ToolException unknown() {
        return new ToolException(ToolError.Code.OUTCOME_UNKNOWN, "The result could not be retained; reconcile before retrying",
                ToolError.Retry.RECONCILE_FIRST, ToolError.Outcome.UNKNOWN);
    }
    static ToolException unavailable() {
        return new ToolException(ToolError.Code.DEPENDENCY_UNAVAILABLE, "Tool state storage is unavailable",
                ToolError.Retry.SAFE_TO_RETRY, ToolError.Outcome.NOT_STARTED);
    }
}
