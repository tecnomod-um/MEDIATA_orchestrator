package org.taniwha.agents;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.taniwha.agents.AgentContracts.*;
import org.taniwha.dto.SystemCapabilitiesDTO;
import org.taniwha.model.NodeMetadata;
import org.taniwha.service.*;
import org.taniwha.tools.*;
import org.taniwha.tools.dto.DiscoveryToolContracts.*;
import org.taniwha.tools.dto.NodeToolContracts.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class JadeDemoRuntimeTest {
    private final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    private final DiscoveryTools discovery=mock(DiscoveryTools.class);
    private final NodeMetadataTools metadata=mock(NodeMetadataTools.class);
    private final NodeDatasetTools datasets=mock(NodeDatasetTools.class);
    private final ToolAccess access=new ToolAccess(mock(UserService.class),mock(ProjectService.class));
    private final org.springframework.security.core.Authentication caller=UsernamePasswordAuthenticationToken.authenticated(
            "alice",null,AuthorityUtils.createAuthorityList("ROLE_USER"));
    private JadeDemoRuntime runtime;
    private int port;

    @BeforeEach void start(TestInfo test) throws Exception {
        try(var socket=new java.net.ServerSocket(0,0,InetAddress.getByName("127.0.0.1"))) { port=socket.getLocalPort(); }
        when(discovery.capabilities(caller)).thenReturn(new SystemCapabilitiesDTO(true,false));
        when(discovery.projects(caller)).thenReturn(List.of(new ProjectSummary("p1","Project","Description")));
        when(discovery.nodes(eq(caller),any())).thenReturn(List.of(new NodeRegistration("n1","Node one",""),new NodeRegistration("n2","Node two","")));
        when(metadata.metadata(any(),any())).thenReturn(new NodeMetadata());
        when(metadata.fdp(any(),any())).thenReturn(new MetadataDocument("text/turtle","@prefix dcat: <http://www.w3.org/ns/dcat#> ."));
        int timeout=test.getTestMethod().orElseThrow().getName().startsWith("deadlines")?2:10;
        runtime=new JadeDemoRuntime(new ReadToolAdapter(discovery,metadata,json,new SummaryToolAdapter(datasets)),access,json,port,timeout);
        runtime.start();
    }
    @AfterEach void stop() { if(runtime!=null) runtime.stop(); }

    @Test void inspectionPublishesLiveGatewayActivityBeforeTheToolReturns() throws Exception {
        var entered=new CountDownLatch(1); var release=new CountDownLatch(1);
        when(metadata.metadata(any(),any())).thenAnswer(call->{
            entered.countDown();
            if(!release.await(5,TimeUnit.SECONDS)) throw new IllegalStateException("Timed out waiting for test release");
            return new NodeMetadata();
        });
        var future=runtime.inspect(caller,new InspectionRequest("p1",1));
        try {
            assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
            assertThat(future).isNotDone();
            var progress=AgentFeedbackFuture.progress(future);
            assertThat(progress.totalSteps()).isEqualTo(5);
            assertThat(progress.events()).extracting(event->event.stage().name()).contains("ASSIGNED","ACCEPTED","STARTED");
            assertThat(progress.events().get(progress.events().size()-1).stage().name()).isEqualTo("STARTED");
            assertThat(json.writeValueAsString(progress)).doesNotContain("alice","mediata-task-proof","userToken","kerberosTgt");
        } finally { release.countDown(); }
        future.get(5,TimeUnit.SECONDS);
        assertThat(AgentFeedbackFuture.progress(future).completedSteps()).isEqualTo(5);
    }

    @Test void summaryPublishesLiveActivityAndRetainsItAfterCompletion() throws Exception {
        var entered=new CountDownLatch(1); var release=new CountDownLatch(1);
        var baseline=json.readTree("[{\"fileName\":\"sample.csv\",\"disclosurePolicyVersion\":4,\"disclosureMode\":\"WHOLE_DATASET\",\"continuousFeatures\":[{\"featureName\":\"Age\",\"count\":20,\"mean\":45}]}]");
        when(datasets.profile(any(),any())).thenAnswer(call->{
            entered.countDown();
            if(!release.await(5,TimeUnit.SECONDS)) throw new IllegalStateException("Timed out waiting for test release");
            return new ProcessingResult(false,null,baseline);
        });
        var future=runtime.summarize(ToolCallContext.readOnly(caller),new DatasetSummaryContracts.Request("p1","n1","sample.csv",List.of(),List.of()),new DatasetSummaryPolicy());
        try {
            assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
            assertThat(AgentFeedbackFuture.progress(future).events()).extracting(event->event.stage().name()).contains("ACCEPTED","STARTED");
            assertThat(future).isNotDone();
        } finally { release.countDown(); }
        future.get(5,TimeUnit.SECONDS);
        assertThat(AgentFeedbackFuture.progress(future).completedSteps()).isEqualTo(1);
        assertThat(AgentFeedbackFuture.progress(future).events()).last().satisfies(event->assertThat(event.stage().name()).isEqualTo("COMPLETED"));
    }

    @Test void summaryAdaptsToReleasedTypesAndExecutesOnlyTheRequestedCohort() throws Exception {
        var request=new DatasetSummaryContracts.Request("p1","n1","sample.csv",List.of("Age"),List.of(
                new DatasetSummaryContracts.Filter("Age",DatasetSummaryContracts.Comparison.GREATER,List.of("18"))));
        var policy=new DatasetSummaryPolicy();
        var baseline=json.readTree("""
                [{"fileName":"sample.csv","disclosurePolicyVersion":4,"disclosureMode":"WHOLE_DATASET",
                "continuousFeatures":[{"featureName":"Age","count":20,"min":10,"max":80,"mean":45,"median":40}]}]
                """);
        var filtered=json.readTree("""
                [{"fileName":"sample.csv","disclosurePolicyVersion":2,"disclosureMode":"COHORT_AGGREGATES",
                "continuousFeatures":[{"featureName":"Age","count":12,"min":20,"max":80,"mean":50,"median":42}]}]
                """);
        when(datasets.profile(any(),eq(policy.profileRequest(request)))).thenAnswer(call->{
            call.<ToolCallContext>getArgument(0).requireApproval("datasets.profile",policy.profileRequest(request));
            return new ProcessingResult(false,null,baseline);
        });
        when(datasets.filter(any(),eq(policy.filterRequest(request,baseline)))).thenAnswer(call->{
            call.<ToolCallContext>getArgument(0).requireApproval("datasets.filter",policy.filterRequest(request,baseline));
            return new ProcessingResult(false,null,filtered);
        });
        var report=runtime.summarize(ToolCallContext.readOnly(caller),request,policy).get(5,TimeUnit.SECONDS);
        assertThat(report.filtered()).isTrue();
        assertThat(report.features()).hasSize(1);
        assertThat(report.features().get(0).mean()).isEqualTo(50);
        assertThat(report.messages()).hasSize(6);
        verify(datasets,times(1)).profile(any(),any()); verify(datasets,times(1)).filter(any(),any());
        assertThat(json.writeValueAsString(report)).doesNotContain("mediata-task-proof","userToken","kerberosTgt");
    }

    @Test void summaryWithoutFiltersReusesProfileAndNeverCallsFilter() throws Exception {
        var request=new DatasetSummaryContracts.Request("p1","n1","sample.csv",List.of(),List.of());
        var baseline=json.readTree("""
                [{"fileName":"sample.csv","disclosurePolicyVersion":4,"disclosureMode":"WHOLE_DATASET",
                "continuousFeatures":[{"featureName":"Age","count":20,"mean":45}]}]
                """);
        when(datasets.profile(any(),any())).thenReturn(new ProcessingResult(false,null,baseline));
        var report=runtime.summarize(ToolCallContext.readOnly(caller),request,new DatasetSummaryPolicy()).get(5,TimeUnit.SECONDS);
        assertThat(report.filtered()).isFalse(); assertThat(report.features()).hasSize(1);
        assertThat(report.messages()).hasSize(3);
        verify(datasets,never()).filter(any(),any());
    }

    @Test void realJadeAgentsDiscoverEachOtherAndExchangeCorrelatedFipaMessages() throws Exception {
        var report=runtime.inspect(caller,new InspectionRequest("p1",1)).get(5,TimeUnit.SECONDS);
        assertThat(report.state()).isEqualTo(RunState.COMPLETED);
        assertThat(report.capabilities().isHl7fhir()).isFalse();
        assertThat(report.projects()).extracting(ProjectSummary::id).containsExactly("p1");
        assertThat(report.nodes()).containsExactly(new NodeCheck("n1","Node one",true,true));
        assertThat(report.failures()).isEmpty();
        assertThat(report.messages()).hasSize(15);
        for(int i=0;i<report.messages().size();i+=3) {
            var request=report.messages().get(i); var agree=report.messages().get(i+1); var inform=report.messages().get(i+2);
            assertThat(request.performative()).isEqualTo("REQUEST"); assertThat(agree.performative()).isEqualTo("AGREE");
            assertThat(inform.performative()).isEqualTo("INFORM");
            assertThat(agree.inReplyTo()).isEqualTo(request.replyWith()); assertThat(inform.inReplyTo()).isEqualTo(request.replyWith());
            assertThat(request.conversationId()).isEqualTo(report.conversationId());
            assertThat(inform.sender()).isEqualTo(request.receiver());
        }
        verify(metadata,times(1)).metadata(any(),eq(new Node("n1","p1")));
        var context=org.mockito.ArgumentCaptor.forClass(ToolCallContext.class);
        verify(metadata).fdp(context.capture(),any());
        assertThat(context.getValue().authentication()).isSameAs(caller);
        assertThatThrownBy(()->context.getValue().requireApproval("schema.remove",null)).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThat(json.writeValueAsString(report)).doesNotContain("mediata-task-proof","userToken","kerberosTgt");
    }

    @Test void dependencyFailureProducesFailureMessageAndOtherReadsContinue() throws Exception {
        when(metadata.metadata(any(),any())).thenThrow(new IllegalStateException("password=private-clinical-details"));
        var report=runtime.inspect(caller,new InspectionRequest("p1",1)).get(5,TimeUnit.SECONDS);
        assertThat(report.state()).isEqualTo(RunState.PARTIAL);
        assertThat(report.nodes()).containsExactly(new NodeCheck("n1","Node one",false,true));
        assertThat(report.messages()).extracting(MessageTrace::performative).contains("FAILURE");
        assertThat(report.failures()).singleElement().satisfies(failure->assertThat(failure.error().code()).isEqualTo(ToolError.Code.INTERNAL_ERROR));
        assertThat(json.writeValueAsString(report)).doesNotContain("private-clinical-details","password=");
    }

    @Test void deadlinesCancelWorkReleaseCapacityAndAcceptAnotherTask() throws Exception {
        var entered=new CountDownLatch(1);
        when(discovery.capabilities(caller)).thenAnswer(invocation->{ entered.countDown(); new CountDownLatch(1).await(); return new SystemCapabilitiesDTO(true,true); });
        var task=runtime.inspect(caller,new InspectionRequest(null,1));
        assertThat(entered.await(1,TimeUnit.SECONDS)).isTrue();
        assertThatThrownBy(()->task.get(5,TimeUnit.SECONDS)).hasCauseInstanceOf(ToolException.class)
                .satisfies(failure->assertThat(((ToolException)failure.getCause()).error().code()).isEqualTo(ToolError.Code.TIMEOUT));
        doReturn(new SystemCapabilitiesDTO(true,false)).when(discovery).capabilities(caller);
        assertThat(runtime.inspect(caller,new InspectionRequest(null,1)).get(5,TimeUnit.SECONDS).state()).isEqualTo(RunState.COMPLETED);
    }

    @Test void boundedCapacityAndShutdownResolveEveryPendingRequest() throws Exception {
        var release=new CountDownLatch(1);
        when(discovery.capabilities(caller)).thenAnswer(invocation->{ release.await(); return new SystemCapabilitiesDTO(true,false); });
        var pending=new ArrayList<CompletableFuture<InspectionReport>>();
        try {
            for(int i=0;i<8;i++) pending.add(runtime.inspect(caller,new InspectionRequest(null,1)));
            assertThatThrownBy(()->runtime.inspect(caller,new InspectionRequest(null,1)))
                    .isInstanceOfSatisfying(ToolException.class,error->assertThat(error.error().code()).isEqualTo(ToolError.Code.CAPACITY_EXCEEDED));
            runtime.stop();
            assertThat(pending).allMatch(CompletableFuture::isCompletedExceptionally);
            assertThat(runtime.isRunning()).isFalse();
        } finally { release.countDown(); }
    }

    @Test void tcpListenerIsLoopbackOnlyAndClosesOnStop() throws Exception {
        try(var socket=new java.net.ServerSocket()) {
            assertThatThrownBy(()->socket.bind(new InetSocketAddress("127.0.0.1",port))).isInstanceOf(java.net.BindException.class);
        }
        var addresses=NetworkInterface.networkInterfaces()
                .filter(network->{ try { return network.isUp(); } catch(SocketException unavailable) { return false; } })
                .flatMap(network->Collections.list(network.getInetAddresses()).stream()).filter(address->address instanceof Inet4Address && !address.isLoopbackAddress()).toList();
        for(var address:addresses) try(var socket=new java.net.ServerSocket()) {
            socket.bind(new InetSocketAddress(address,port));
        }
        runtime.stop();
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
        boolean closed=false;
        while(System.nanoTime()<deadline) {
            try(var socket=new java.net.ServerSocket()) { socket.setReuseAddress(true); socket.bind(new InetSocketAddress("127.0.0.1",port)); closed=true; break; }
            catch(java.net.BindException expected) { Thread.sleep(100); }
        }
        assertThat(closed).isTrue();
    }

    @Test void unauthenticatedCallerCannotCreateAnAgent() {
        assertThatThrownBy(()->runtime.inspect(null,new InspectionRequest(null,1)))
                .isInstanceOf(org.springframework.security.authentication.AuthenticationCredentialsNotFoundException.class);
    }
}
