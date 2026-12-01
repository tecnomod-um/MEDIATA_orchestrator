package org.taniwha.tools;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.junit.jupiter.api.Test;
import org.taniwha.tools.dto.ProcessingToolContracts.*;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ToolSchemasContractTest {
    record Request(@NotNull CleaningOptions options, @NotNull MappingSpec mappingSpec,
                   @NotBlank @Size(max = 40) String name, @Size(min = 1, max = 4) List<String> columns,
                   Map<String, JsonNode> filters) { }

    @Test
    void schemaPreservesValidationEnumsDefaultsAndClosedKnownObjects() {
        JsonNode root = ToolSchemas.schema(Request.class);
        JsonNode request = dereference(root, root);
        assertFalse(request.path("additionalProperties").asBoolean(true));
        assertTrue(request.path("required").toString().contains("options"));
        assertTrue(request.path("required").toString().contains("name"));
        assertEquals(1, request.at("/properties/name/minLength").asInt());
        assertEquals(40, request.at("/properties/name/maxLength").asInt());
        assertEquals(4, request.at("/properties/columns/maxItems").asInt());
        JsonNode cleaning = dereference(root, request.at("/properties/options"));
        assertFalse(cleaning.path("additionalProperties").asBoolean(true));
        assertEquals(0, cleaning.at("/properties/decimalPlaces/minimum").asInt(-1));
        assertEquals(15, cleaning.at("/properties/decimalPlaces/maximum").asInt());
        assertFalse(cleaning.at("/properties/numericMode").has("default"));
        JsonNode mode = dereference(root, cleaning.at("/properties/numericMode"));
        assertTrue(mode.path("enum").toString().contains("int_round"));
        assertFalse(mode.path("enum").toString().contains("INT_ROUND"));
        assertEquals(1, cleaning.at("/properties/mergeSimilarityThreshold/maximum").asInt());
        assertNoExternalReferences(root);
    }

    @Test
    void schemaDocumentsOpenJsonDocumentsWithoutClosingTheirChildren() {
        JsonNode root = ToolSchemas.schema(Request.class);
        JsonNode request = dereference(root, root);
        JsonNode mapping = dereference(root, request.at("/properties/mappingSpec"));
        for (String field : List.of("specVersion", "ruleLanguage", "targetSchema", "sources", "datasetBindings", "mappings"))
            assertTrue(mapping.path("properties").has(field), field);
        JsonNode target = mapping.at("/properties/targetSchema");
        assertFalse(target.path("description").asText().isBlank());
        assertNotEquals("false", target.path("additionalProperties").toString());
        assertOpenValues(target);
        JsonNode definition = dereference(root, mapping.at("/properties/mappings/items"));
        JsonNode rule = dereference(root, definition.at("/properties/rules/items"));
        assertFalse(rule.path("additionalProperties").asBoolean(true));
        assertFalse(rule.at("/properties/logic/description").asText().isBlank());
        assertNotEquals("false", rule.at("/properties/logic/additionalProperties").toString());
        assertOpenValues(rule.at("/properties/logic"));
        assertNotEquals("false", request.at("/properties/filters/additionalProperties").toString());
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
    @JsonSubTypes(@JsonSubTypes.Type(value = Concrete.class, name = "concrete"))
    interface Polymorphic { }
    record Concrete(String value) implements Polymorphic { }
    record Envelope(Polymorphic payload) { }

    @Test
    void doesNotClosePolymorphicBaseOrMutateCachedSchemas() {
        JsonNode root = ToolSchemas.schema(Envelope.class);
        JsonNode envelope = dereference(root, root);
        JsonNode payload = dereference(root, envelope.at("/properties/payload"));
        assertNotEquals("false", payload.path("additionalProperties").toString());
        ((com.fasterxml.jackson.databind.node.ObjectNode) root).put("changed", true);
        assertFalse(ToolSchemas.schema(Envelope.class).has("changed"));
    }

    private static JsonNode dereference(JsonNode root, JsonNode value) {
        return value.has("$ref") ? root.at(value.path("$ref").asText().substring(1)) : value;
    }
    private static void assertOpenValues(JsonNode schema) {
        JsonNode values = schema.path("additionalProperties");
        assertTrue(values.asBoolean(false) || (values.isObject() && values.isEmpty()),
                () -> "Dynamic values must accept scalars, arrays, objects and null: " + values);
    }
    private static void assertNoExternalReferences(JsonNode node) {
        if (node.has("$ref")) assertTrue(node.path("$ref").asText().startsWith("#/$defs/"));
        node.forEach(ToolSchemasContractTest::assertNoExternalReferences);
    }
}
