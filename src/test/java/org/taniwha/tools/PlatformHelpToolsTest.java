package org.taniwha.tools;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.taniwha.dto.SystemCapabilitiesDTO;
import org.taniwha.service.SystemService;
import org.taniwha.tools.dto.PlatformHelpContracts.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.List;

class PlatformHelpToolsTest {
    private final SystemService system=mock(SystemService.class);
    private final PlatformHelpTools tools=new PlatformHelpTools(new ToolAccess(null,null),system);
    private final org.springframework.security.core.Authentication caller=UsernamePasswordAuthenticationToken.authenticated("user",null,List.of());
    @Test void rejectsAnonymousRequestsBeforeReadingAnyCapability() {
        assertThatThrownBy(()->tools.explain(null,new Question(Topic.OVERVIEW,null)))
                .isInstanceOf(org.springframework.security.core.AuthenticationException.class);
        verifyNoInteractions(system);
    }
    @Test void answersSupportedQuestionsInEitherLanguageWithoutPretendingToBeAClinicalModel() {
        when(system.getCapabilities()).thenReturn(new SystemCapabilitiesDTO(false,false));
        var result=tools.explain(caller,new Question(Topic.AUTO,"Como puedo armonizar mis datos?"));
        assertThat(result.topic()).isEqualTo(Topic.HARMONIZATION);
        assertThat(result.matchedQuestion()).isTrue();
        assertThat(result.limitations()).anyMatch(text->text.contains("human review"));
        var agents=tools.explain(caller,new Question(Topic.AUTO,"What happens with multiple users and agents?"));
        assertThat(agents.topic()).isEqualTo(Topic.AGENT_TASKS);
        assertThat(agents.explanation()).contains("shared specialist", "separate coordinators");
    }
    @Test void unknownQuestionsHaveAnExplicitFallbackAndInputsAreBounded() {
        when(system.getCapabilities()).thenReturn(new SystemCapabilitiesDTO(false,false));
        var result=tools.explain(caller,new Question(Topic.AUTO,"Explain quantum entanglement"));
        assertThat(result.matchedQuestion()).isFalse(); assertThat(result.explanation()).contains("could not match");
        assertThatThrownBy(()->new Question(Topic.AUTO,"x".repeat(501))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void helpReportsActualOptionalConfigurationRatherThanAssumingItIsInstalled() {
        when(system.getCapabilities()).thenReturn(new SystemCapabilitiesDTO(true,false));
        var result=tools.explain(caller,new Question(Topic.OPTIONAL_SERVICES,null));
        assertThat(result.semanticIntegrationEnabled()).isTrue(); assertThat(result.fhirEnabled()).isFalse();
        assertThat(result.limitations()).anyMatch(text->text.contains("example fixture"));
    }

    @ParameterizedTest @EnumSource(value=Topic.class,names="AUTO",mode=EnumSource.Mode.EXCLUDE)
    void everyExplicitTopicHasUsableGuidanceAndOverridesQuestionInference(Topic topic) {
        when(system.getCapabilities()).thenReturn(new SystemCapabilitiesDTO(false,false));
        var result=tools.explain(caller,new Question(topic,"SNOMED"));
        assertThat(result.topic()).isEqualTo(topic);
        assertThat(result.title()).isNotBlank(); assertThat(result.explanation()).isNotBlank();
        assertThat(result.steps()).isNotEmpty().allMatch(step->!step.isBlank());
        assertThat(result.limitations()).isNotEmpty(); assertThat(result.relatedViews()).isNotEmpty();
        assertThat(result.semanticIntegrationEnabled()).isFalse(); assertThat(result.fhirEnabled()).isFalse();
    }

    @ParameterizedTest @CsvSource({
        "Can I harmonize patient records here?,PRIVACY",
        "Node login failed,TROUBLESHOOTING",
        "Find SNOMED concepts,TERMINOLOGY",
        "Inspect dataset lineage,PROVENANCE",
        "Apply crosswalk mappings,HARMONIZATION",
        "Show statistics and filters,DISCOVERY",
        "What does the coordinator do?,AGENT_TASKS",
        "Generate RDF,OPTIONAL_SERVICES",
        "Connect to my proyecto,PROJECTS",
        "What is MEDIATA?,OVERVIEW"
    })
    void routesQuestionsToMaintainedTopicsWithSafetyGuidanceTakingPrecedence(String question,Topic topic) {
        when(system.getCapabilities()).thenReturn(new SystemCapabilitiesDTO(false,false));
        assertThat(tools.explain(caller,new Question(Topic.AUTO,question)).topic()).isEqualTo(topic);
    }
}
