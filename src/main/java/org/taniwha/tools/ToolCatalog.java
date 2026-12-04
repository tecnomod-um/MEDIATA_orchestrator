package org.taniwha.tools;

import org.springframework.aop.support.AopUtils;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.JsonNode;

@Component
public class ToolCatalog {
    private final List<Descriptor> operations;

    public ToolCatalog(List<ToolProvider> providers, ToolAvailability availability) {
        List<Descriptor> descriptors = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (ToolProvider provider : providers) {
            for (var method : AopUtils.getTargetClass(provider).getMethods()) {
                ToolOperation operation = method.getAnnotation(ToolOperation.class);
                if (operation == null) continue;
                if (operation.version() < 1 || !operation.name().matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+")
                        || operation.description().isBlank() || !names.add(operation.name())) {
                    throw new IllegalStateException("Invalid or duplicate tool name: " + operation.name());
                }
                Class<?>[] parameters = method.getParameterTypes();
                if (parameters.length < 1 || parameters.length > 2
                        || (parameters[0] != Authentication.class && parameters[0] != ToolCallContext.class)
                        || method.getReturnType() == void.class) {
                    throw new IllegalStateException("Invalid typed tool contract: " + operation.name());
                }
                boolean mutation = operation.effect() == ToolOperation.Effect.WRITE || operation.effect() == ToolOperation.Effect.START_PROCESSING;
                if (mutation && parameters[0] != ToolCallContext.class) throw new IllegalStateException("Mutations require a host context: " + operation.name());
                Type input = parameters.length == 1 ? Void.class : method.getGenericParameterTypes()[1];
                if (mutation && operation.permission() == ToolOperation.Permission.NODE_ACCESS
                        && (parameters.length != 2 || !org.taniwha.tools.dto.NodeScope.class.isAssignableFrom(parameters[1]))) {
                    throw new IllegalStateException("Node mutations require an explicit node scope: " + operation.name());
                }
                Type output = method.getGenericReturnType();
                JsonNode outputSchema = ToolSchemas.schema(output);
                if (method.isAnnotationPresent(org.springframework.lang.Nullable.class)) outputSchema = ToolSchemas.nullable(outputSchema);
                descriptors.add(new Descriptor(operation.name(), operation.description(), operation.effect(),
                        operation.permission(), input, output, operation.version(), operation.execution(), operation.cancellationSupported(),
                        mutation ? ToolError.Retry.SAME_INVOCATION : ToolError.Retry.SAFE_TO_RETRY,
                        mutation ? 86400 : 0, ToolSchemas.schema(input), outputSchema,
                        operation.capability(), availability.enabled(operation.capability())));
            }
        }
        descriptors.sort(Comparator.comparing(Descriptor::name));
        this.operations = List.copyOf(descriptors);
    }

    public List<Descriptor> operations() {
        return operations;
    }

    // Caller credentials are deliberately excluded from the discoverable input contract.
    public record Descriptor(String name, String description, ToolOperation.Effect effect,
                             ToolOperation.Permission permission, @JsonIgnore Type inputType, @JsonIgnore Type outputType,
                             int contractVersion, ToolOperation.Execution execution, boolean cancellationSupported,
                             ToolError.Retry retryPolicy, int idempotencyRetentionSeconds,
                             JsonNode inputSchema, JsonNode outputSchema,
                             ToolOperation.Capability capability, boolean enabled) {
        public JsonNode inputSchema() { return inputSchema.deepCopy(); }
        public JsonNode outputSchema() { return outputSchema.deepCopy(); }
    }
}
