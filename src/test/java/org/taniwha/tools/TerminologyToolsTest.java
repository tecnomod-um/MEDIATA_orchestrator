package org.taniwha.tools;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.taniwha.dto.SystemCapabilitiesDTO;
import org.taniwha.service.DependencyServiceException;
import org.taniwha.service.RDFService;
import org.taniwha.service.SystemService;
import org.taniwha.tools.dto.TerminologyToolRequests.ClassFields;
import org.taniwha.tools.dto.TerminologyToolRequests.Search;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class TerminologyToolsTest {
    private final RDFService rdf = mock(RDFService.class);
    private final SystemService system = mock(SystemService.class);
    private final ToolAccess access = new ToolAccess(null, null);
    private final Authentication caller = new UsernamePasswordAuthenticationToken("user", "", List.of());
    private TerminologyTools tools;

    @BeforeEach
    void setUp() {
        tools = new TerminologyTools(rdf, access, system);
    }

    @Test
    void disabledOntologyNeverCallsRdf() {
        when(system.getCapabilities()).thenReturn(new SystemCapabilitiesDTO(false, true));
        assertDisabled(() -> tools.searchClasses(caller, new Search("Patient")));
        assertDisabled(() -> tools.classFields(caller, new ClassFields("Patient")));
        verifyNoInteractions(rdf);
    }

    @Test
    void snomedIsIndependentOfRdfCapability() {
        when(rdf.getSNOMEDTermSuggestionsStrict("diabetes")).thenReturn(List.of());
        assertThat(tools.searchSnomed(caller, new Search("diabetes"))).isEmpty();
        verifyNoInteractions(system);
        verify(rdf).getSNOMEDTermSuggestionsStrict("diabetes");
    }

    @Test
    void ontologyUsesStrictCallsAndPreservesValidEmptyResults() {
        when(system.getCapabilities()).thenReturn(new SystemCapabilitiesDTO(true, false));
        when(rdf.getClassSuggestionsStrict("Patient")).thenReturn(List.of());
        when(rdf.getClassFieldsStrict("Patient")).thenReturn(List.of());
        assertThat(tools.searchClasses(caller, new Search("Patient"))).isEmpty();
        assertThat(tools.classFields(caller, new ClassFields("Patient"))).isEmpty();
        verify(rdf).getClassSuggestionsStrict("Patient");
        verify(rdf).getClassFieldsStrict("Patient");
        verifyNoMoreInteractions(rdf);
    }

    @Test
    void dependencyFailureIsNotConvertedToEmpty() {
        when(system.getCapabilities()).thenReturn(new SystemCapabilitiesDTO(true, false));
        var failure = new DependencyServiceException(DependencyServiceException.Kind.INVALID_RESPONSE);
        when(rdf.getClassSuggestionsStrict("Patient")).thenThrow(failure);
        assertThatThrownBy(() -> tools.searchClasses(caller, new Search("Patient"))).isSameAs(failure);
    }

    @Test
    void authenticationPrecedesCapabilityCheck() {
        assertThatThrownBy(() -> tools.searchClasses(null, new Search("Patient")))
                .isInstanceOf(org.springframework.security.core.AuthenticationException.class);
        verifyNoInteractions(system, rdf);
    }

    private static void assertDisabled(Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(DependencyServiceException.class,
                failure -> assertThat(failure.getKind()).isEqualTo(DependencyServiceException.Kind.DISABLED));
    }
}
