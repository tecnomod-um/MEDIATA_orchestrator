package org.taniwha.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.taniwha.service.ProjectService;
import org.taniwha.service.UserService;
import org.taniwha.tools.dto.NodeToolContracts.Node;
import org.taniwha.tools.state.ToolInvocationStore;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ToolPolicyTest {
    private final ObjectMapper json = new ObjectMapper();
    private final UserService users = mock(UserService.class);
    private final ProjectService projects = mock(ProjectService.class);
    private final MemoryInvocationStore store = new MemoryInvocationStore();
    private final ToolAccess access = new ToolAccess(users, projects);
    private final ToolCallContext context = new ToolCallContext(UsernamePasswordAuthenticationToken.authenticated(
            "alice", null, AuthorityUtils.createAuthorityList("ROLE_USER")), null, null, Set.of());
    private final Request input = new Request(new Node("n1", "p1"), "first");

    @BeforeEach
    void setUp() {
        when(users.userHasAccessToNode("alice", "n1")).thenReturn(true);
        when(projects.getProjectNodeIds("p1")).thenReturn(List.of("n1"));
    }

    @Test
    void approvalIsBoundToCallerInvocationVersionExpiryAndExactInput() {
        var approved = context.withApproval("example.write", input, Duration.ofMinutes(1));
        approved.requireApproval("example.write", 1, input);
        assertThatThrownBy(() -> approved.requireApproval("example.write", new Request(new Node("n2", "p1"), "first"))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> approved.requireApproval("example.write", 2, input)).isInstanceOf(AccessDeniedException.class);
        var expired = new ToolApproval("alice", context.invocationId(), "example.write", 1, ToolFingerprint.input(input), Instant.now().minusSeconds(1));
        var expiredContext = new ToolCallContext(context.authentication(), null, null, context.invocationId(), Set.of(expired));
        assertThatThrownBy(() -> expiredContext.requireApproval("example.write", input)).isInstanceOf(AccessDeniedException.class);
        var current = new ToolApproval("alice", context.invocationId(), "example.write", 1, ToolFingerprint.input(input), Instant.now().plusSeconds(60));
        var wrongInvocation = new ToolCallContext(context.authentication(), null, null, "different", Set.of(current));
        assertThatThrownBy(() -> wrongInvocation.requireApproval("example.write", input)).isInstanceOf(AccessDeniedException.class);
        var otherUser = UsernamePasswordAuthenticationToken.authenticated("bob", null, AuthorityUtils.createAuthorityList("ROLE_USER"));
        var wrongCaller = new ToolCallContext(otherUser, null, null, context.invocationId(), Set.of(current));
        assertThatThrownBy(() -> wrongCaller.requireApproval("example.write", input)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> context.withApproval("example.write", input, Duration.ofHours(1))).isInstanceOf(IllegalArgumentException.class);
        var reversed = new java.util.LinkedHashMap<String, Integer>(); reversed.put("b", 2); reversed.put("a", 1);
        assertThat(ToolFingerprint.input(java.util.Map.of("a", 1, "b", 2))).isEqualTo(ToolFingerprint.input(reversed));
    }

    @Test
    void typedSpringProxyReplaysCompletedWritesWithoutRepeatingBusinessLogic() {
        var effects = new Effects();
        try (var runtime = runtime(effects)) {
            var proxy = runtime.getBean(Effects.class);
            var approved = context.withApproval("example.write", input, Duration.ofMinutes(1));
            Receipt first = proxy.write(approved, input);
            Receipt replay = proxy.write(approved, input);
            assertThat(replay).isEqualTo(first);
            assertThat(effects.calls).hasValue(1);
            when(users.userHasAccessToNode("alice", "n1")).thenReturn(false);
            assertToolError(() -> proxy.write(approved, input), ToolError.Code.ACCESS_DENIED);
            assertThat(effects.calls).hasValue(1);
        }
    }

    @Test
    void sameInvocationWithDifferentApprovedInputConflicts() {
        try (var runtime = runtime(new Effects())) {
            var proxy = runtime.getBean(Effects.class);
            proxy.write(context.withApproval("example.write", input, Duration.ofMinutes(1)), input);
            var changed = new Request(input.node(), "changed");
            assertToolError(() -> proxy.write(context.withApproval("example.write", changed, Duration.ofMinutes(1)), changed), ToolError.Code.CONFLICT);
        }
    }

    @Test
    void concurrentDuplicateCannotStartASecondExecution() throws Exception {
        var effects = new Effects(); effects.block = true;
        var executor = Executors.newSingleThreadExecutor();
        try (var runtime = runtime(effects)) {
            var proxy = runtime.getBean(Effects.class);
            var approved = context.withApproval("example.write", input, Duration.ofMinutes(1));
            var first = executor.submit(() -> proxy.write(approved, input));
            assertThat(effects.entered.await(5, TimeUnit.SECONDS)).isTrue();
            try { assertToolError(() -> proxy.write(approved, input), ToolError.Code.IN_PROGRESS); }
            finally { effects.release.countDown(); }
            assertThat(first.get(5, TimeUnit.SECONDS).text()).isEqualTo("first");
            assertThat(effects.calls).hasValue(1);
        } finally { effects.release.countDown(); executor.shutdownNow(); }
    }

    @Test
    void uncertainRemoteOutcomeIsRetainedAndNeverResubmitted() {
        var effects = new Effects(); effects.fail = true;
        var approved = context.withApproval("example.write", input, Duration.ofMinutes(1));
        try (var runtime = runtime(effects)) {
            var proxy = runtime.getBean(Effects.class);
            assertToolError(() -> proxy.write(approved, input), ToolError.Code.OUTCOME_UNKNOWN);
            assertToolError(() -> proxy.write(approved, input), ToolError.Code.OUTCOME_UNKNOWN);
            assertThat(effects.calls).hasValue(1);
        }
        try (var restarted = runtime(new Effects())) {
            assertToolError(() -> restarted.getBean(Effects.class).write(approved, input), ToolError.Code.OUTCOME_UNKNOWN);
        }
    }

    @Test
    void failedOrInvalidToolCallsNeverExposeTheirExceptionMessage() {
        var exception = ToolErrors.classify(new IllegalStateException("password=secret; patient=private"), false);
        assertThat(exception.error().code()).isEqualTo(ToolError.Code.INTERNAL_ERROR);
        assertThat(exception.getMessage()).doesNotContain("secret", "patient");
        assertThat(ToolErrors.classify(new IllegalArgumentException("sensitive"), false).error().code()).isEqualTo(ToolError.Code.INVALID_INPUT);
    }

    @Test
    void failureRecordingACompletedEffectDoesNotPermitResubmission() throws Throwable {
        ToolInvocationStore unavailable = spy(store);
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("private storage details"))
                .when(unavailable).complete(anyString(), anyString());
        var guard = new ToolInvocationGuard(access, json, unavailable, ToolTestSupport.availability(), ToolTestSupport.validator());
        var method = Effects.class.getMethod("write", ToolCallContext.class, Request.class);
        var approved = context.withApproval("example.write", input, Duration.ofMinutes(1));
        var calls = new AtomicInteger();
        ToolInvocationGuard.Invocation effect = arguments -> new Receipt(calls.incrementAndGet(), "first");
        assertToolError(() -> guard.invoke(method, new Object[]{approved, input}, effect), ToolError.Code.OUTCOME_UNKNOWN);
        assertToolError(() -> guard.invoke(method, new Object[]{approved, input}, effect), ToolError.Code.OUTCOME_UNKNOWN);
        assertThat(calls).hasValue(1);
    }

    @Test
    void discoverySchemasAreSelfContainedVersionedAndExcludeCredentials() throws Exception {
        var catalog = new ToolCatalog(List.of(new Effects()), ToolTestSupport.availability());
        var definition = catalog.operations().get(0);
        assertThat(definition.contractVersion()).isEqualTo(1);
        assertThat(definition.retryPolicy()).isEqualTo(ToolError.Retry.SAME_INVOCATION);
        String serialized = json.writeValueAsString(definition);
        assertThat(serialized).contains("$schema", "$defs").doesNotContain("components/schemas", "inputType", "userToken", "kerberosTgt");
        ((com.fasterxml.jackson.databind.node.ObjectNode) definition.inputSchema()).removeAll();
        assertThat(definition.inputSchema().has("$schema")).isTrue();
    }

    @Test
    void explicitMultiNodeScopeRechecksAllParticipantsBeforeReplay() throws Throwable {
        when(users.userHasAccessToNode("alice", "n2")).thenReturn(true);
        when(projects.getProjectNodeIds("p1")).thenReturn(List.of("n1","n2"));
        var request=new MultiRequest(List.of(new Node("n1","p1"),new Node("n2","p1")));
        var approved=context.withApproval("example.multi",request,Duration.ofMinutes(1));
        var guard=new ToolInvocationGuard(access,json,store,ToolTestSupport.availability(),ToolTestSupport.validator());
        var method=MultiEffect.class.getMethod("write",ToolCallContext.class,MultiRequest.class);
        var calls=new AtomicInteger();
        ToolInvocationGuard.Invocation effect=arguments->new Receipt(calls.incrementAndGet(),"done");
        guard.invoke(method,new Object[]{approved,request},effect);
        when(users.userHasAccessToNode("alice","n2")).thenReturn(false);
        assertToolError(()->guard.invoke(method,new Object[]{approved,request},effect),ToolError.Code.ACCESS_DENIED);
        assertThat(calls).hasValue(1);
    }

    @Test
    void disabledCapabilitiesAreDiscoverableButCannotExecute() throws Throwable {
        var system=mock(org.taniwha.service.SystemService.class);
        when(system.getCapabilities()).thenReturn(new org.taniwha.dto.SystemCapabilitiesDTO(false,false));
        var availability=new ToolAvailability(system);
        var catalog=new ToolCatalog(List.of(new DisabledEffect()),availability);
        assertThat(catalog.operations().get(0).enabled()).isFalse();
        assertThat(catalog.operations().get(0).capability()).isEqualTo(ToolOperation.Capability.FHIR);
        var guard=new ToolInvocationGuard(access,json,store,availability,ToolTestSupport.validator());
        var calls=new AtomicInteger();
        var method=DisabledEffect.class.getMethod("read",org.springframework.security.core.Authentication.class);
        assertToolError(()->guard.invoke(method,new Object[]{context.authentication()},args->calls.incrementAndGet()),ToolError.Code.CAPABILITY_DISABLED);
        assertThat(calls).hasValue(0);
    }

    record MultiRequest(List<Node> participants) implements org.taniwha.tools.dto.NodeScope {
        public List<Node> scopedNodes() { return participants; }
    }
    static class MultiEffect implements ToolProvider {
        @ToolOperation(name="example.multi",description="Test multi-node request",effect=ToolOperation.Effect.WRITE,permission=ToolOperation.Permission.NODE_ACCESS)
        public Receipt write(ToolCallContext context,MultiRequest request) { return new Receipt(1,"done"); }
    }
    static class DisabledEffect implements ToolProvider {
        @ToolOperation(name="example.disabled",description="Optional capability",capability=ToolOperation.Capability.FHIR)
        public String read(org.springframework.security.core.Authentication caller) { return "example"; }
    }

    private AnnotationConfigApplicationContext runtime(Effects effects) {
        var runtime = new AnnotationConfigApplicationContext();
        runtime.registerBean(ToolAccess.class, () -> access);
        runtime.registerBean(ObjectMapper.class, () -> json);
        runtime.registerBean(ToolInvocationStore.class, () -> store);
        runtime.registerBean(ToolAvailability.class, ToolTestSupport::availability);
        runtime.registerBean(jakarta.validation.Validator.class, ToolTestSupport::validator);
        runtime.registerBean(Effects.class, () -> effects);
        runtime.register(ToolInvocationGuard.class, ToolProxyConfiguration.class);
        runtime.refresh(); return runtime;
    }

    private static void assertToolError(org.assertj.core.api.ThrowableAssert.ThrowingCallable operation, ToolError.Code code) {
        assertThatThrownBy(operation).isInstanceOfSatisfying(ToolException.class, failure -> assertThat(failure.error().code()).isEqualTo(code));
    }

    record Request(Node node, String text) implements org.taniwha.tools.dto.NodeScope.Single { }
    record Receipt(int sequence, String text) { }
    static class Effects implements ToolProvider {
        final AtomicInteger calls = new AtomicInteger();
        final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        boolean block, fail;
        @ToolOperation(name = "example.write", description = "Test mutation", effect = ToolOperation.Effect.WRITE, permission = ToolOperation.Permission.NODE_ACCESS)
        public Receipt write(ToolCallContext context, Request request) throws RuntimeException {
            int count = calls.incrementAndGet(); entered.countDown();
            if (block) try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException(interrupted); }
            if (fail) throw new NodeToolClient.NodeToolException(502, "private remote error");
            return new Receipt(count, request.text());
        }
    }
}
