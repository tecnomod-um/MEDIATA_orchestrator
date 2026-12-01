package org.taniwha.agents;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.access.AccessDeniedException;
import org.taniwha.tools.ToolCallContext;
import org.taniwha.tools.dto.NodeToolContracts.*;
import java.time.Instant;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

class SummarySessionScopeTest {
    @Test void grantsOnlyAdmittedExactComputationsInOrderWithoutExpandingScope() throws Exception {
        var request=new DatasetSummaryContracts.Request("p1","n1","sample.csv",List.of("Age"),List.of(
                new DatasetSummaryContracts.Filter("Age",DatasetSummaryContracts.Comparison.GREATER,List.of("18"))));
        var policy=new DatasetSummaryPolicy();
        var caller=UsernamePasswordAuthenticationToken.authenticated("alice",null,List.of());
        var session=new InspectionSession<DatasetSummaryContracts.Report>(request,policy,ToolCallContext.readOnly(caller),Instant.now().plusSeconds(30));
        var profile=new AgentContracts.SummaryProfile(policy.profileRequest(request));
        assertThatThrownBy(()->session.executionContext(profile)).isInstanceOf(AccessDeniedException.class);
        assertThat(session.claim("first",profile)).isTrue();
        session.executionContext(profile).requireApproval("datasets.profile",profile.request());
        var wrong=new AgentContracts.SummaryProfile(new Datasets(new Node("n2","p1"),List.of("sample.csv")));
        assertThatThrownBy(()->session.executionContext(wrong)).isInstanceOf(AccessDeniedException.class);
        var baseline=new ObjectMapper().readTree("""
                [{"fileName":"sample.csv","disclosurePolicyVersion":4,"disclosureMode":"WHOLE_DATASET",
                "continuousFeatures":[{"featureName":"Age","count":20}]}]
                """);
        var filter=new AgentContracts.SummaryFilter(policy.filterRequest(request,baseline));
        assertThatThrownBy(()->session.executionContext(filter)).isInstanceOf(AccessDeniedException.class);
        session.baseline(baseline);
        assertThat(session.claim("second",filter)).isTrue();
        session.executionContext(filter).requireApproval("datasets.filter",filter.request());
        assertThat(session.claim("third",profile)).isFalse();
        assertThatThrownBy(()->session.executionContext(new AgentContracts.Capabilities())).isInstanceOf(AccessDeniedException.class);
        session.result.cancel(true);
    }
}
