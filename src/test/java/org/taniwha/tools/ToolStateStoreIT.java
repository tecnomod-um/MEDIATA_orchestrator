package org.taniwha.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import org.taniwha.service.ProjectService;
import org.taniwha.service.UserService;
import org.taniwha.tools.dto.NodeToolContracts.*;
import org.taniwha.tools.state.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@Testcontainers
class ToolStateStoreIT {
    @Container
    static final GenericContainer<?> MONGO = new GenericContainer<>(DockerImageName.parse("mongo:7.0"))
            .withExposedPorts(27017);
    private static MongoClient client;
    private static MongoTemplate mongo;
    private final ObjectMapper json = new ObjectMapper();

    @BeforeAll
    static void connect() {
        client = MongoClients.create("mongodb://" + MONGO.getHost() + ":" + MONGO.getMappedPort(27017));
        mongo = new MongoTemplate(client, "tool_state_test_" + UUID.randomUUID().toString().replace("-", ""));
        new ToolStateIndexes(mongo).run(null);
    }

    @AfterAll
    static void close() { if (client != null) client.close(); }

    @Test
    void atomicInvocationClaimWorksAcrossIndependentStoreInstances() throws Exception {
        var executor = Executors.newFixedThreadPool(8);
        var start = new CountDownLatch(1);
        String invocation = UUID.randomUUID().toString();
        try {
            List<Future<Boolean>> claims = new ArrayList<>();
            for (int i = 0; i < 8; i++) claims.add(executor.submit(() -> {
                start.await(); return new MongoToolInvocationStore(mongo, json).claim("alice", "test.write", invocation, "hash").acquired();
            }));
            start.countDown();
            int winners = 0; for (var claim : claims) if (claim.get(10, TimeUnit.SECONDS)) winners++;
            assertThat(winners).isEqualTo(1);
        } finally { executor.shutdownNow(); }
    }

    @Test
    void typedResultReplaysAfterRestartAndRequestPayloadIsNotStored() throws Throwable {
        var user = mock(UserService.class);
        when(user.userHasAccessToNode("alice", "n1")).thenReturn(true);
        var access = new ToolAccess(user, mock(ProjectService.class));
        var context = ToolCallContext.readOnly(UsernamePasswordAuthenticationToken.authenticated("alice", null,
                AuthorityUtils.createAuthorityList("ROLE_USER")));
        var input = new FileQuery(new Node("n1", null), Category.DATASET_ELEMENTS, "private-payload.csv");
        context = context.withApproval("test.write", input, Duration.ofMinutes(1));
        var method = Fixture.class.getMethod("write", ToolCallContext.class, FileQuery.class);
        AtomicInteger calls = new AtomicInteger();
        var first = new ToolInvocationGuard(access, json, new MongoToolInvocationStore(mongo, json), ToolTestSupport.availability(), ToolTestSupport.validator());
        Object receipt = first.invoke(method, new Object[]{context, input}, args -> {
            calls.incrementAndGet(); return new OperationResult(true, "saved");
        });
        var restarted = new ToolInvocationGuard(access, json, new MongoToolInvocationStore(mongo, json), ToolTestSupport.availability(), ToolTestSupport.validator());
        assertThat(restarted.invoke(method, new Object[]{context, input}, args -> {
            calls.incrementAndGet(); return null;
        })).isEqualTo(receipt);
        assertThat(calls).hasValue(1);
        assertThat(mongo.getCollection(MongoToolInvocationStore.COLLECTION).find().into(new ArrayList<>()).toString())
                .doesNotContain("private-payload.csv", "userToken", "kerberosTgt");
    }

    @Test
    void resultClaimAndCacheSurviveRestartAndRemainCallerScoped() throws Exception {
        String id = UUID.randomUUID().toString();
        var store = new MongoToolJobStore(mongo);
        store.remember("alice", "n1", JobKind.CLEANING, id);
        var job = store.find("alice", "n1", JobKind.CLEANING, id);
        var executor = Executors.newFixedThreadPool(6);
        try {
            List<Future<Boolean>> claims = new ArrayList<>();
            for (int i = 0; i < 6; i++) claims.add(executor.submit(() -> new MongoToolJobStore(mongo).claimResult(job)));
            int winners = 0; for (var claim : claims) if (claim.get(10, TimeUnit.SECONDS)) winners++;
            assertThat(winners).isEqualTo(1);
        } finally { executor.shutdownNow(); }
        store.completeResult(job, "{\"completed\":true}");
        var restarted = new MongoToolJobStore(mongo);
        assertThat(restarted.find("alice", "n1", JobKind.CLEANING, id).resultState()).isEqualTo(ToolJobStore.ResultState.COMPLETE);
        assertThat(restarted.find("alice", "n1", JobKind.CLEANING, id).resultJson()).contains("completed");
        assertThat(restarted.find("bob", "n1", JobKind.CLEANING, id)).isNull();
        assertThat(restarted.find("alice", "n2", JobKind.CLEANING, id)).isNull();
        assertThat(restarted.find("alice", "n1", JobKind.HARMONIZATION, id)).isNull();
    }

    @Test
    void uncertainConsumingReadIsFencedAfterRestart() {
        var store = new MongoToolJobStore(mongo);
        String id = UUID.randomUUID().toString();
        store.remember("alice", "n1", JobKind.DISCOVERY, id);
        var job = store.find("alice", "n1", JobKind.DISCOVERY, id);
        assertThat(store.claimResult(job)).isTrue(); store.uncertainResult(job);
        var restarted = new MongoToolJobStore(mongo);
        assertThat(restarted.find("alice", "n1", JobKind.DISCOVERY, id).resultState()).isEqualTo(ToolJobStore.ResultState.UNKNOWN);
        assertThat(restarted.claimResult(job)).isFalse();
    }

    @Test
    void collectionsHaveExpiryIndexes() {
        for (String collection : List.of(MongoToolInvocationStore.COLLECTION, MongoToolJobStore.COLLECTION)) {
            var index = mongo.getCollection(collection).listIndexes().into(new ArrayList<>()).stream()
                    .filter(item -> "tool_state_expiry".equals(item.getString("name"))).findFirst().orElseThrow();
            assertThat(((Number) index.get("expireAfterSeconds")).longValue()).isZero();
            assertThat(index.get("key", Document.class)).containsKey("expiresAt");
        }
    }

    static class Fixture {
        @ToolOperation(name = "test.write", description = "Test mutation", effect = ToolOperation.Effect.WRITE, permission = ToolOperation.Permission.NODE_ACCESS)
        public OperationResult write(ToolCallContext context, FileQuery request) { return new OperationResult(true, "saved"); }
    }
}
