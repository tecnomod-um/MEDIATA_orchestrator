package org.taniwha.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.TreeMap;

final class ToolFingerprint {
    private static final ObjectMapper JSON = JsonMapper.builder().findAndAddModules().build();
    private ToolFingerprint() { }

    static String input(Object input) { return hash(canonical(JSON.valueToTree(input)).toString()); }

    static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 is required", e); }
    }

    private static JsonNode canonical(JsonNode value) {
        if (value.isObject()) {
            var fields = new TreeMap<String, JsonNode>();
            value.fields().forEachRemaining(field -> fields.put(field.getKey(), canonical(field.getValue())));
            ObjectNode result = JSON.createObjectNode(); fields.forEach(result::set); return result;
        }
        if (value.isArray()) {
            var result = JSON.createArrayNode(); value.forEach(item -> result.add(canonical(item))); return result;
        }
        return value;
    }
}
