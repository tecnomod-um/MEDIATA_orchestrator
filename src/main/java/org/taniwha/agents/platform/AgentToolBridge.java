package org.taniwha.agents.platform;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validator;
import org.springframework.aop.support.AopUtils;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.taniwha.dto.ColumnInFileDTO;
import org.taniwha.dto.MappingSuggestRequestDTO;
import org.taniwha.dto.SimilarColumnsRequestDTO;
import org.taniwha.service.ProjectService;
import org.taniwha.tools.*;
import org.taniwha.tools.dto.DiscoveryToolContracts.NodeQuery;
import org.taniwha.tools.dto.NodeScope;
import org.taniwha.tools.dto.ProvenanceToolContracts.*;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.taniwha.agents.platform.PlatformContracts.*;

@Component
@ConditionalOnProperty(name = "mediata.agents.enabled", havingValue = "true")
public class AgentToolBridge {
    private static final Set<String> GLOBAL_ONLY = Set.of("projects.save", "schema.save", "schema.remove");
    private final ToolCatalog catalog;
    private final SpecialistRolePolicy roles;
    private final ObjectMapper json;
    private final Validator validator;
    private final ToolAccess access;
    private final ProjectService projects;
    private final Map<String, Binding> bindings;

    public AgentToolBridge(ToolCatalog catalog, List<ToolProvider> providers, SpecialistRolePolicy roles,
                           ObjectMapper json, Validator validator, ToolAccess access, ProjectService projects) {
        this.catalog = catalog;
        this.roles = roles;
        this.json = json.copy().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_IGNORED_PROPERTIES)
                .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS);
        this.validator = validator;
        this.access = access;
        this.projects = projects;
        var methods = new HashMap<String, Binding>();
        for (ToolProvider bean : providers) {
            for (Method method : AopUtils.getTargetClass(bean).getMethods()) {
                ToolOperation operation = method.getAnnotation(ToolOperation.class);
                if (operation == null) continue;
                roles.roleFor(operation.name());
                if (methods.putIfAbsent(operation.name(), new Binding(bean, method)) != null) {
                    throw new IllegalStateException("Duplicate tool binding: " + operation.name());
                }
            }
        }
        if (!methods.keySet().equals(catalog.operations().stream().map(ToolCatalog.Descriptor::name)
                .collect(java.util.stream.Collectors.toSet()))) {
            throw new IllegalStateException("Tool bindings do not match the catalog");
        }
        this.bindings = Map.copyOf(methods);
    }

    public List<ToolCatalog.Descriptor> catalogue() { return catalog.operations(); }

    public ToolCatalog.Descriptor describe(Step step) {
        var descriptor = descriptor(step);
        decode(step, descriptor);
        return descriptor;
    }

    public Object approvalInput(Step step) { return decode(step, descriptor(step)); }

    public Step normalize(Step step) {
        Object typed = approvalInput(step);
        return new Step(step.tool(), step.version(), typed == null ? json.createObjectNode() : json.valueToTree(typed));
    }

    public void preflight(ToolCallContext context, Scope scope, Step step) {
        preflight(context, scope, step, descriptor(step), approvalInput(step));
    }

    public JsonNode invoke(Role role, ToolCallContext context, Scope scope, Step step) {
        if (roles.roleFor(step.tool()) != Objects.requireNonNull(role, "Role is required")) {
            throw new AccessDeniedException("Tool is not assigned to this specialist");
        }
        var descriptor = descriptor(step);
        Object input = decode(step, descriptor);
        preflight(context, scope, step, descriptor, input);
        if (descriptor.effect() == ToolOperation.Effect.WRITE || descriptor.effect() == ToolOperation.Effect.START_PROCESSING) {
            context.requireApproval(step.tool(), step.version(), input);
        }
        Binding binding = bindings.get(step.tool());
        Object caller = binding.method().getParameterTypes()[0] == ToolCallContext.class
                ? context : context.authentication();
        Object[] arguments = binding.method().getParameterCount() == 1
                ? new Object[]{caller} : new Object[]{caller, input};
        Object result;
        try {
            // Reflect on the registered bean, never on an unwrapped AOP target.
            result = binding.method().invoke(binding.bean(), arguments);
        } catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof Error fatal) throw fatal;
            throw ToolErrors.classify(failure.getCause(), descriptor.effect() == ToolOperation.Effect.WRITE
                    || descriptor.effect() == ToolOperation.Effect.START_PROCESSING);
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException("Registered tool is not invocable", failure);
        }
        try {
            byte[] encoded = json.writerFor(json.constructType(descriptor.outputType())).writeValueAsBytes(result);
            if (encoded.length > MAX_RESULT_BYTES) {
                throw new ToolException(ToolError.Code.RESULT_UNAVAILABLE, "Tool result exceeds 2 MB",
                        ToolError.Retry.NEVER, ToolError.Outcome.COMPLETED);
            }
            return json.readTree(encoded);
        } catch (IOException failure) {
            throw new ToolException(ToolError.Code.RESULT_UNAVAILABLE, "Tool result cannot be represented as JSON",
                    ToolError.Retry.NEVER, ToolError.Outcome.COMPLETED);
        }
    }

    private ToolCatalog.Descriptor descriptor(Step step) {
        Objects.requireNonNull(step, "Step is required");
        return catalog.operations().stream().filter(d -> d.name().equals(step.tool()))
                .filter(d -> d.contractVersion() == step.version()).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown tool or contract version"));
    }

    private Object decode(Step step, ToolCatalog.Descriptor descriptor) {
        JsonNode input = step.input();
        if (descriptor.inputType() == Void.class) {
            if (!input.isNull() && !(input.isObject() && input.isEmpty())) {
                throw new IllegalArgumentException("This tool requires null or empty object input");
            }
            return null;
        }
        if (input.isNull()) throw new IllegalArgumentException("Tool input is required");
        try {
            Object typed = json.readerFor(json.constructType(descriptor.inputType())).readValue(json.writeValueAsBytes(input));
            if (!validator.validate(typed).isEmpty()) throw new IllegalArgumentException("Tool input violates its contract");
            return typed;
        } catch (IOException failure) {
            throw new IllegalArgumentException("Tool input violates its declared JSON contract");
        }
    }

    private void preflight(ToolCallContext context, Scope scope, Step step, ToolCatalog.Descriptor descriptor, Object input) {
        Objects.requireNonNull(context, "Host context is required");
        Objects.requireNonNull(scope, "Scope is required");
        var caller = context.authentication();
        access.requireUser(caller);
        if (scope.kind() == ScopeKind.GLOBAL || descriptor.permission() == ToolOperation.Permission.ADMIN) access.requireAdmin(caller);
        if (GLOBAL_ONLY.contains(step.tool()) && scope.kind() != ScopeKind.GLOBAL) {
            throw new AccessDeniedException("This operation requires global scope");
        }
        if (!descriptor.enabled()) throw new ToolException(ToolError.Code.CAPABILITY_DISABLED,
                "This capability is disabled in this deployment", ToolError.Retry.NEVER, ToolError.Outcome.NOT_STARTED);
        if (input instanceof NodeScope nodes) {
            for (var node : nodes.scopedNodes()) {
                requireMatchingProject(scope, node.projectId());
                access.requireProjectNode(caller, node.projectId(), node.nodeId());
            }
        }
        if (input instanceof NodeQuery query) requireMatchingProject(scope, query.projectId());
        if (input instanceof org.taniwha.tools.dto.NodeToolContracts.Harmonization request) {
            for (var source : request.mappingSpec().sources())
                access.requireProjectNode(caller,request.node().projectId(),source.nodeId());
            for (var binding : request.mappingSpec().datasetBindings())
                access.requireProjectNode(caller,request.node().projectId(),binding.nodeId());
        }
        String projectId = input instanceof ProjectQuery query ? query.projectId()
                : input instanceof ActivityQuery query ? query.projectId()
                : input instanceof EventQuery query ? query.projectId() : null;
        if (projectId != null) requireMatchingProject(scope, projectId);
        if (input instanceof MappingSuggestRequestDTO request && request.getElementFiles() != null) {
            for (var column : request.getElementFiles()) requireColumn(context, scope, column);
        }
        if (input instanceof SimilarColumnsRequestDTO request) {
            requireColumn(context, scope, request.getAnchor());
            if (request.getCandidates() != null) for (var column : request.getCandidates()) requireColumn(context, scope, column);
        }
        if (descriptor.permission() == ToolOperation.Permission.PROJECT_ACCESS && !access.isAdmin(caller)) {
            String requiredProject = projectId != null ? projectId : scope.projectId();
            if (requiredProject == null || projects.getProjectNodeIds(requiredProject).stream().noneMatch(n -> access.canAccessNode(caller, n))) {
                throw new AccessDeniedException("Project access denied");
            }
        }
    }

    private void requireColumn(ToolCallContext context, Scope scope, ColumnInFileDTO column) {
        if (column == null || column.getNodeId() == null || column.getNodeId().isBlank()) {
            throw new IllegalArgumentException("Mapping columns require an explicit node ID");
        }
        access.requireProjectNode(context.authentication(), scope.projectId(), column.getNodeId());
    }

    private void requireMatchingProject(Scope scope, String projectId) {
        if (scope.kind() == ScopeKind.PROJECT && !scope.projectId().equals(projectId)) {
            throw new AccessDeniedException("Tool reference must match the plan project");
        }
    }

    private record Binding(ToolProvider bean, Method method) { }
}
