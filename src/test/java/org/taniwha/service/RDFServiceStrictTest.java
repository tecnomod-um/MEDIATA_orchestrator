package org.taniwha.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;
import org.taniwha.config.RestTemplateConfig;
import org.taniwha.dto.OntologyTermDTO;

import java.net.URI;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.taniwha.service.DependencyServiceException.Kind.*;

class RDFServiceStrictTest {
    private RDFService service;
    private RestTemplate rest;
    private RestTemplateConfig config;

    @BeforeEach
    void setUp() {
        rest = mock(RestTemplate.class);
        config = mock(RestTemplateConfig.class);
        when(config.getRestTemplate()).thenReturn(rest);
        service = new RDFService(config);
        ReflectionTestUtils.setField(service, "serviceUrl", "http://rdf");
        ReflectionTestUtils.setField(service, "snowstormApiUrl", "http://snowstorm");
        ReflectionTestUtils.setField(service, "snowstormApiBranch", "MAIN");
    }

    @Test
    void rdfEmptyArraysAreValidButMissingBodiesAreNot() {
        rdfResponse(ResponseEntity.ok(List.of()));
        assertThat(service.getClassSuggestionsStrict("absent")).isEmpty();
        assertThat(service.getClassFieldsStrict("Patient")).isEmpty();

        rdfResponse(ResponseEntity.ok().build());
        assertFailure(() -> service.getClassSuggestionsStrict("absent"), INVALID_RESPONSE);
        assertFailure(() -> service.getClassFieldsStrict("Patient"), INVALID_RESPONSE);
    }

    @Test
    void rdfUnavailableIsNotAnEmptyResultAndLegacyRemainsFailsoft() {
        when(rest.exchange(anyString(), eq(HttpMethod.GET), isNull(), any(ParameterizedTypeReference.class)))
                .thenThrow(new ResourceAccessException("private upstream address"));
        assertFailure(() -> service.getClassSuggestionsStrict("Patient"), UNAVAILABLE);
        assertFailure(() -> service.getClassFieldsStrict("Patient"), UNAVAILABLE);
        assertThat(service.getClassSuggestions("Patient")).isEmpty();
        assertThat(service.getClassFields("Patient")).isEmpty();

        rdfResponse(ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build());
        assertFailure(() -> service.getClassSuggestionsStrict("Patient"), UNAVAILABLE);
        assertFailure(() -> service.getClassFieldsStrict("Patient"), UNAVAILABLE);
    }

    @Test
    void rdfMalformedEntriesAreRejectedButValidFilteringCanBeEmpty() {
        rdfResponse(ResponseEntity.ok(List.of("Patient")));
        assertThat(service.getClassSuggestionsStrict("absent")).isEmpty();
        rdfResponse(ResponseEntity.ok(List.of("")));
        assertFailure(() -> service.getClassSuggestionsStrict("Patient"), INVALID_RESPONSE);
        rdfResponse(ResponseEntity.ok(List.of(Map.of("optional", "yes"))));
        assertFailure(() -> service.getClassFieldsStrict("Patient"), INVALID_RESPONSE);
        rdfResponse(ResponseEntity.ok(List.of(Map.of("name", "age", "optional", true, "type", "integer"))));
        assertThat(service.getClassFieldsStrict("Patient")).hasSize(1);
    }

    @Test
    void malformedJsonIsAnInvalidResponseNotAnOutage() {
        RestTemplate realRest = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(realRest).build();
        when(config.getRestTemplate()).thenReturn(realRest);
        server.expect(requestTo("http://rdf/types"))
                .andRespond(withSuccess("{broken", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://rdf/form/Patient"))
                .andRespond(withSuccess("{broken", MediaType.APPLICATION_JSON));
        assertFailure(() -> service.getClassSuggestionsStrict("Patient"), INVALID_RESPONSE);
        assertFailure(() -> service.getClassFieldsStrict("Patient"), INVALID_RESPONSE);
        server.verify();
    }

    @Test
    void strictRdfDoesNotUsePreflightOrCachedHealthToInferOutcome() {
        ReflectionTestUtils.setField(service, "pythonProbeEnabled", true);
        ReflectionTestUtils.setField(service, "pythonHealthUrl", "invalid://health");
        assertThat(service.getClassSuggestions("Patient")).isEmpty();
        verifyNoInteractions(rest);
        rdfResponse(ResponseEntity.ok(List.of("Patient")));
        assertThat(service.getClassSuggestionsStrict("Patient")).hasSize(1);
    }

    @Test
    void snowstormEmptyMustBeValidAcrossEveryAttempt() {
        snowstormResponse(ResponseEntity.ok(Map.of("items", List.of())));
        assertThat(service.getSNOMEDTermSuggestionsStrict("diabetes")).isEmpty();
        verify(rest, times(2)).exchange(any(URI.class), eq(HttpMethod.GET), isNull(), eq(Map.class));

        snowstormResponse(ResponseEntity.ok(Map.of()));
        assertFailure(() -> service.getSNOMEDTermSuggestionsStrict("diabetes"), INVALID_RESPONSE);
        snowstormResponse(ResponseEntity.ok(Map.of("items", List.of(Map.of("conceptId", "123")))));
        assertFailure(() -> service.getSNOMEDTermSuggestionsStrict("diabetes"), INVALID_RESPONSE);
        snowstormResponse(ResponseEntity.ok(Map.of("items", List.of(
                Map.of("conceptId", "123", "term", Map.of("bad", "label"))))));
        assertFailure(() -> service.getSNOMEDTermSuggestionsStrict("diabetes"), INVALID_RESPONSE);
        snowstormResponse(ResponseEntity.ok().build());
        assertFailure(() -> service.getSNOMEDTermSuggestionsStrict("diabetes"), INVALID_RESPONSE);
    }

    @Test
    void snowstormFailedFallbackCannotBecomeSuccessfulEmptyAndStatusIsPerCall() {
        when(rest.exchange(any(URI.class), eq(HttpMethod.GET), isNull(), eq(Map.class)))
                .thenThrow(new ResourceAccessException("private upstream address"))
                .thenReturn(ResponseEntity.ok(Map.of("items", List.of())));
        assertFailure(() -> service.getSNOMEDTermSuggestionsStrict("diabetes"), UNAVAILABLE);
        assertThat(service.getSNOMEDTermSuggestionsStrict("diabetes")).isEmpty();

        snowstormResponse(ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build());
        assertFailure(() -> service.getSNOMEDTermSuggestionsStrict("diabetes"), UNAVAILABLE);
        assertThat(service.getSNOMEDTermSuggestions("diabetes")).isEmpty();
    }

    @Test
    void snowstormCanRecoverUsefulPartialResultsFromFallback() {
        when(rest.exchange(any(URI.class), eq(HttpMethod.GET), isNull(), eq(Map.class)))
                .thenThrow(new ResourceAccessException("unavailable"))
                .thenReturn(ResponseEntity.ok(Map.of("items", List.of(
                        Map.of("conceptId", "123", "term", "Diabetes"), Map.of("invalid", true)))));
        assertThat(service.getSNOMEDTermSuggestionsStrict("diabetes"))
                .extracting(OntologyTermDTO::getLabel).containsExactly("Diabetes");
    }

    @Test
    void malformedResponseTakesPrecedenceOverFailedFallback() {
        when(rest.exchange(any(URI.class), eq(HttpMethod.GET), isNull(), eq(Map.class)))
                .thenReturn(ResponseEntity.ok(Map.of("items", "not an array")))
                .thenThrow(new ResourceAccessException("unavailable"));
        assertFailure(() -> service.getSNOMEDTermSuggestionsStrict("diabetes"), INVALID_RESPONSE);
    }

    private void rdfResponse(ResponseEntity<?> response) {
        doReturn(response).when(rest).exchange(anyString(), eq(HttpMethod.GET), isNull(), any(ParameterizedTypeReference.class));
    }

    private void snowstormResponse(ResponseEntity<?> response) {
        doReturn(response).when(rest).exchange(any(URI.class), eq(HttpMethod.GET), isNull(), eq(Map.class));
    }

    private static void assertFailure(Runnable call, DependencyServiceException.Kind kind) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(DependencyServiceException.class,
                failure -> assertThat(failure.getKind()).isEqualTo(kind))
                .hasMessageNotContaining("private");
    }
}
