package org.taniwha.agents.platform;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.access.AccessDeniedException;
import org.taniwha.tools.*;
import org.taniwha.tools.dto.NodeToolContracts.*;
import java.util.List;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

class AgentChoicesControllerTest {
    @SuppressWarnings("unchecked") private final ObjectProvider<AgentPlanService> plans=mock(ObjectProvider.class);
    private final NodeFileTools files=mock(NodeFileTools.class);
    private final ToolAccess access=mock(ToolAccess.class);
    private final AgentChoicesController controller=new AgentChoicesController(plans,files,access);
    private final TestingAuthenticationToken caller=new TestingAuthenticationToken("user","", "ROLE_USER");
    private final FilesQuery request=new FilesQuery(new Node("n","p"),Category.DATASETS);
    @Test void disabledAgentsCannotUseTheSelectorTransport() {
        assertThatThrownBy(()->controller.files(caller,request,"Bearer token","tgt")).isInstanceOf(ToolException.class);
        verifyNoInteractions(files);
    }
    @Test void requiresProjectMembershipAndDoesNotMaskDenial() {
        when(plans.getIfAvailable()).thenReturn(mock(AgentPlanService.class));
        doThrow(new AccessDeniedException("denied")).when(access).requireProjectNode(caller,"p","n");
        assertThatThrownBy(()->controller.files(caller,request,"Bearer token","tgt")).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(files);
    }
    @Test void delegatesOnlyToTypedFileListingWithHostHeldCredentials() {
        when(plans.getIfAvailable()).thenReturn(mock(AgentPlanService.class));
        when(files.list(any(),eq(request))).thenReturn(List.of(new FileInfo("sample.csv",42,1,2)));
        assertThat(controller.files(caller,request,"Bearer token","tgt")).extracting(FileInfo::name).containsExactly("sample.csv");
        var context=org.mockito.ArgumentCaptor.forClass(ToolCallContext.class);
        verify(files).list(context.capture(),eq(request));
        assertThat(context.getValue().authentication()).isSameAs(caller);
        assertThatThrownBy(()->controller.files(caller,new FilesQuery(new Node("n",null),Category.DATASETS),"Bearer token","tgt")).isInstanceOf(IllegalArgumentException.class);
    }
}
