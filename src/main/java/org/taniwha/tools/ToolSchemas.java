package org.taniwha.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.core.util.Json31;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.introspect.AnnotatedMember;
import jakarta.validation.constraints.*;

import java.lang.reflect.Type;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

final class ToolSchemas {
    private static final ConcurrentHashMap<Type, JsonNode> CACHE = new ConcurrentHashMap<>();
    private ToolSchemas() { }

    static JsonNode schema(Type type) { return CACHE.computeIfAbsent(type, ToolSchemas::resolve).deepCopy(); }

    static JsonNode nullable(JsonNode schema) {
        var root=Json31.mapper().createObjectNode();
        var value=(ObjectNode)schema.deepCopy();
        var dialect=value.remove("$schema");
        var definitions=value.remove("$defs");
        if(dialect!=null) root.set("$schema",dialect);
        if(definitions!=null) root.set("$defs",definitions);
        root.putArray("anyOf").add(value).addObject().put("type","null");
        return root;
    }

    private static JsonNode resolve(Type type) {
        var mapper = Json31.mapper();
        if (type == Void.class) return mapper.createObjectNode().put("$schema", "https://json-schema.org/draft/2020-12/schema")
                .put("type", "object").put("maxProperties", 0);
        var resolved = ModelConverters.getInstance(true).resolveAsResolvedSchema(new AnnotatedType(type).resolveAsRef(true));
        if (resolved.schema == null) throw new IllegalStateException("Cannot describe tool contract: " + type.getTypeName());
        ObjectNode root = mapper.valueToTree(resolved.schema);
        root.put("$schema", "https://json-schema.org/draft/2020-12/schema");
        ObjectNode definitions = mapper.createObjectNode();
        resolved.referencedSchemas.forEach((name, value) -> definitions.set(name, mapper.valueToTree(value)));
        if (!definitions.isEmpty()) root.set("$defs", definitions);
        localReferences(root);
        enrich(mapper.constructType(type), root, root, new HashSet<>());
        return root;
    }

    // Swagger handles most annotations, but record-component validation metadata is
    // not consistently propagated by every converter version. Read Jackson's wire properties.
    private static void enrich(JavaType type, JsonNode schema, ObjectNode root, Set<String> visited) {
        if (schema.has("$ref")) schema = root.at(schema.path("$ref").asText().substring(1));
        if (!(schema instanceof ObjectNode object)) return;
        if (type.isMapLikeType()) {
            enrich(type.getContentType(), object.path("additionalProperties"), root, visited);
            return;
        }
        if (type.isCollectionLikeType() || type.isArrayType()) {
            enrich(type.getContentType(), object.path("items"), root, visited);
            return;
        }
        Class<?> raw = type.getRawClass();
        if (JsonNode.class.isAssignableFrom(raw) || raw.isEnum() || raw.getName().startsWith("java.")
                || !visited.add(type.toCanonical())) return;
        var bean = Json31.mapper().getSerializationConfig().introspect(type);
        boolean polymorphic = bean.getClassInfo().hasAnnotation(JsonTypeInfo.class) || bean.getClassInfo().hasAnnotation(JsonSubTypes.class)
                || object.has("allOf") || object.has("anyOf") || object.has("oneOf");
        if (object.has("properties") && !polymorphic && bean.findAnyGetter() == null && !object.has("additionalProperties")) {
            object.put("additionalProperties", false);
        }
        for (var property : bean.findProperties()) {
            JsonNode child = object.path("properties").path(property.getName());
            if (!(child instanceof ObjectNode childObject)) continue;
            AnnotatedMember member = property.getField() != null ? property.getField() : property.getPrimaryMember();
            if (member == null) continue;
            if (member.hasAnnotation(NotNull.class) || member.hasAnnotation(NotBlank.class) || member.hasAnnotation(NotEmpty.class)) {
                var required = object.withArray("required");
                boolean exists = false;
                for (JsonNode name : required) if (name.asText().equals(property.getName())) exists = true;
                if (!exists) required.add(property.getName());
            }
            JavaType propertyType = property.getPrimaryType();
            String minKey = propertyType.isMapLikeType() ? "minProperties" : propertyType.isCollectionLikeType() || propertyType.isArrayType() ? "minItems" : "minLength";
            String maxKey = minKey.replace("min", "max");
            Size size = member.getAnnotation(Size.class);
            if (size != null) { childObject.put(minKey, size.min()); if (size.max() != Integer.MAX_VALUE) childObject.put(maxKey, size.max()); }
            if (member.hasAnnotation(NotBlank.class) || member.hasAnnotation(NotEmpty.class)) {
                childObject.put(minKey, Math.max(1, childObject.path(minKey).asInt()));
            }
            Min min = member.getAnnotation(Min.class);
            Max max = member.getAnnotation(Max.class);
            if (min != null) childObject.put("minimum", min.value());
            if (max != null) childObject.put("maximum", max.value());
            DecimalMin decimalMin = member.getAnnotation(DecimalMin.class);
            DecimalMax decimalMax = member.getAnnotation(DecimalMax.class);
            if (decimalMin != null) childObject.put(decimalMin.inclusive() ? "minimum" : "exclusiveMinimum", new java.math.BigDecimal(decimalMin.value()));
            if (decimalMax != null) childObject.put(decimalMax.inclusive() ? "maximum" : "exclusiveMaximum", new java.math.BigDecimal(decimalMax.value()));
            enrich(propertyType, childObject, root, visited);
        }
    }

    private static void localReferences(JsonNode node) {
        if (node.isObject()) {
            if (node.path("$ref").isTextual()) {
                ((ObjectNode) node).put("$ref", node.path("$ref").asText().replace("#/components/schemas/", "#/$defs/"));
            }
            node.elements().forEachRemaining(ToolSchemas::localReferences);
        } else if (node.isArray()) node.forEach(ToolSchemas::localReferences);
    }
}
