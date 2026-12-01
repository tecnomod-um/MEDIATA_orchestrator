package org.taniwha.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.taniwha.tools.state.ToolInvocationStore;

import java.lang.reflect.Method;
import java.time.Instant;

@Component
public class ToolInvocationGuard {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ToolInvocationGuard.class);
    private final ToolAccess access;
    private final ObjectMapper json;
    private final ToolInvocationStore store;
    private final ToolAvailability availability;
    private final jakarta.validation.Validator validator;

    public ToolInvocationGuard(ToolAccess access, ObjectMapper json, ToolInvocationStore store, ToolAvailability availability,
                               jakarta.validation.Validator validator) {
        this.access = access; this.json = json; this.store = store; this.availability = availability; this.validator = validator;
    }

    @FunctionalInterface
    public interface Invocation { Object proceed(Object[] arguments) throws Throwable; }

    public Object invoke(Method method, Object[] arguments, Invocation invocation) throws Throwable {
        ToolOperation operation = method.getAnnotation(ToolOperation.class);
        boolean mutation = operation.effect() == ToolOperation.Effect.WRITE || operation.effect() == ToolOperation.Effect.START_PROCESSING;
        ToolInvocationStore.Entry claimed = null;
        boolean started = false;
        try {
            Object caller = arguments[0];
            ToolCallContext context = caller instanceof ToolCallContext ctx ? ctx : null;
            Authentication authentication = context == null ? (Authentication) caller : context.authentication();
            access.requireUser(authentication);
            availability.require(operation.capability());
            Object input = arguments.length == 1 ? null : arguments[1];
            if (arguments.length == 2) {
                if (input == null) throw new IllegalArgumentException("Tool input is required");
                input = json.convertValue(input, json.getTypeFactory().constructType(method.getGenericParameterTypes()[1]));
                if (!validator.validate(input).isEmpty()) throw new IllegalArgumentException("Tool input violates its contract");
                arguments = arguments.clone(); arguments[1] = input;
            }
            if (mutation) {
                if (context == null) throw new IllegalArgumentException("Mutations require a host invocation context");
                if (operation.permission() == ToolOperation.Permission.ADMIN) access.requireAdmin(authentication);
                if (input instanceof org.taniwha.tools.dto.NodeScope scope) {
                    for (var node : scope.scopedNodes()) {
                        access.requireProjectNode(authentication, node.projectId(), node.nodeId());
                    }
                }
                context.requireApproval(operation.name(), operation.version(), input);
                String fingerprint = operation.version() + ":" + ToolFingerprint.input(input);
                var claim = store.claim(authentication.getName(), operation.name(), context.invocationId(), fingerprint);
                if (!claim.entry().fingerprint().equals(fingerprint)) throw new ToolException(ToolError.Code.CONFLICT,
                        "This invocation ID is already bound to different input or contract version", ToolError.Retry.NEVER, ToolError.Outcome.NOT_STARTED);
                if (!claim.acquired()) return replay(claim.entry(), method);
                claimed = claim.entry();
            }
            started = mutation;
            Object result = invocation.proceed(arguments);
            if (claimed != null) store.complete(claimed.key(), json.writeValueAsString(result));
            return result;
        } catch (Throwable failure) {
            if (failure instanceof Error fatal) throw fatal;
            ToolException classified = ToolErrors.classify(failure, started);
            if (claimed != null) {
                try { store.fail(claimed.key(), classified.error()); }
                catch (RuntimeException unavailable) {
                    classified = new ToolException(ToolError.Code.OUTCOME_UNKNOWN,
                            "Execution outcome could not be recorded; reconcile before retrying",
                            ToolError.Retry.RECONCILE_FIRST, ToolError.Outcome.UNKNOWN);
                }
            }
            if (classified.error().code() == ToolError.Code.INTERNAL_ERROR || classified.error().outcome() == ToolError.Outcome.UNKNOWN) {
                log.error("Tool failed operation={} diagnosticId={} type={}", operation.name(),
                        classified.error().diagnosticId(), failure.getClass().getName(), failure);
            }
            throw classified;
        }
    }

    private Object replay(ToolInvocationStore.Entry entry, Method method) throws java.io.IOException {
        return switch (entry.state()) {
            case SUCCEEDED -> {
                try { yield json.readValue(entry.resultJson(), json.getTypeFactory().constructType(method.getGenericReturnType())); }
                catch (java.io.IOException corrupt) { throw new ToolException(ToolError.Code.RESULT_UNAVAILABLE,
                        "The recorded result cannot be read; the operation will not be resubmitted",
                        ToolError.Retry.RECONCILE_FIRST, ToolError.Outcome.COMPLETED); }
            }
            case FAILED, UNKNOWN -> throw entry.error() == null ? unknown() : new ToolException(entry.error());
            case RUNNING -> {
                if (entry.startedAt().plusSeconds(600).isBefore(Instant.now())) throw unknown();
                throw new ToolException(ToolError.Code.IN_PROGRESS, "This invocation is already running",
                        ToolError.Retry.SAME_INVOCATION, ToolError.Outcome.IN_PROGRESS);
            }
        };
    }

    private static ToolException unknown() {
        return new ToolException(ToolError.Code.OUTCOME_UNKNOWN, "The earlier execution requires reconciliation; it will not be resubmitted",
                ToolError.Retry.RECONCILE_FIRST, ToolError.Outcome.UNKNOWN);
    }
}
