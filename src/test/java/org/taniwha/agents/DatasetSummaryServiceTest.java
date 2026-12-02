package org.taniwha.agents;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;
import org.taniwha.tools.*;
import org.taniwha.tools.dto.DiscoveryToolContracts.*;
import org.taniwha.tools.dto.NodeToolContracts.*;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DatasetSummaryServiceTest {
    private final JadeDemoRuntime runtime=mock(JadeDemoRuntime.class);
    private final DiscoveryTools discovery=mock(DiscoveryTools.class);
    private final NodeFileTools files=mock(NodeFileTools.class);
    private final ToolAccess access=mock(ToolAccess.class);
    private final DatasetSummaryPolicy policy=new DatasetSummaryPolicy();
    private final DatasetSummaryService service=new DatasetSummaryService(runtime,policy,discovery,files,access);
    private final org.springframework.security.core.Authentication alice=UsernamePasswordAuthenticationToken.authenticated("alice",null,List.of());
    private final ToolCallContext context=ToolCallContext.readOnly(alice);
    private final DatasetSummaryContracts.Request request=new DatasetSummaryContracts.Request("p1","n1","sample.csv",List.of(),List.of());
    private final CompletableFuture<DatasetSummaryContracts.Report> future=new CompletableFuture<>();
    @AfterEach void close() { service.close(); }
    private void prepare() {
        when(discovery.projects(alice)).thenReturn(List.of(new ProjectSummary("p1","Project","")));
        when(files.list(eq(context),any())).thenReturn(List.of(new FileInfo("sample.csv",100,0,0)));
        when(runtime.summarize(context,request,policy)).thenReturn(future);
    }
    @Test void refusesUnlistedFilesBeforeStartingAnAgent() {
        prepare(); when(files.list(eq(context),any())).thenReturn(List.of());
        assertThatThrownBy(()->service.start(context,request)).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(runtime);
    }
    @Test void publishesOnlyTheOwnersLiveActivityAndFreezesItOnCancellation() {
        prepare();
        var tracked=new AgentFeedbackFuture<DatasetSummaryContracts.Report>(1);
        when(runtime.summarize(context,request,policy)).thenReturn(tracked);
        var started=service.start(context,request);
        tracked.event(org.taniwha.agents.platform.PlatformContracts.ProgressStage.STARTED,"datasets.profile","Working");
        assertThat(service.get(alice,started.id()).progress().events()).hasSize(2);
        var bob=UsernamePasswordAuthenticationToken.authenticated("bob",null,List.of());
        assertThatThrownBy(()->service.get(bob,started.id())).isInstanceOf(ResponseStatusException.class);
        var stopped=service.cancel(alice,started.id());
        tracked.event(org.taniwha.agents.platform.PlatformContracts.ProgressStage.COMPLETED,"datasets.profile","Late result");
        assertThat(service.get(alice,started.id()).progress()).isEqualTo(stopped.progress());
    }
    @Test void projectAndNodeAuthorizationAreRequiredBeforeFileAccess() {
        assertThatThrownBy(()->service.start(context,request)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(files,runtime);
        prepare(); doThrow(new AccessDeniedException("denied")).when(access).requireProjectNode(alice,"p1","n1");
        assertThatThrownBy(()->service.start(context,request)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(files,runtime);
    }
    @Test void isolatesOwnersRechecksAccessAndCancelsOnlyTheOwnedTask() {
        prepare(); var started=service.start(context,request);
        var bob=UsernamePasswordAuthenticationToken.authenticated("bob",null,List.of());
        assertThatThrownBy(()->service.get(bob,started.id())).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(()->service.cancel(bob,started.id())).isInstanceOf(ResponseStatusException.class);
        when(discovery.projects(alice)).thenReturn(List.of());
        assertThatThrownBy(()->service.get(alice,started.id())).isInstanceOf(AccessDeniedException.class);
        when(discovery.projects(alice)).thenReturn(List.of(new ProjectSummary("p1","Project","")));
        var cancelled=service.cancel(alice,started.id());
        assertThat(cancelled.state()).isEqualTo(AgentActionContracts.State.CANCELLED);
        assertThat(future).isCancelled(); assertThat(service.cancel(alice,started.id())).isSameAs(cancelled);
    }
    @Test void preventsDuplicateStartsAndSanitizesTerminalFailures() {
        prepare(); var started=service.start(context,request);
        assertThatThrownBy(()->service.start(context,request)).isInstanceOf(ResponseStatusException.class);
        future.completeExceptionally(new IllegalArgumentException("secret clinical criteria"));
        var failed=service.get(alice,started.id());
        assertThat(failed.state()).isEqualTo(AgentActionContracts.State.FAILED);
        assertThat(failed.error().code()).isEqualTo(ToolError.Code.INVALID_INPUT);
        assertThat(failed.toString()).doesNotContain("secret clinical criteria");
        assertThat(failed.finishedAt()).isNotNull();
    }
    @Test void catalogueUsesDatasetCategoryAndNoFileContents() {
        prepare(); when(discovery.nodes(eq(alice),any())).thenReturn(List.of(new NodeRegistration("n1","Node one","")));
        assertThat(service.datasets(context,"p1")).containsExactly(new DatasetSummaryService.DatasetChoice("n1","Node one","sample.csv",100));
        verify(files).list(context,new FilesQuery(new Node("n1","p1"),Category.DATASETS));
        verifyNoMoreInteractions(files); verifyNoInteractions(runtime);
    }
}
