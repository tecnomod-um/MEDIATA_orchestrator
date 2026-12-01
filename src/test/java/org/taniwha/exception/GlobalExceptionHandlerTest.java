package org.taniwha.exception;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class GlobalExceptionHandlerTest {

    private GlobalExceptionHandler globalExceptionHandler;

    @BeforeEach
    void setUp() {
        globalExceptionHandler = new GlobalExceptionHandler();
    }

    @Test
    void testHandleAllExceptions_RuntimeException() {
        Exception exception = new RuntimeException("Test runtime exception");

        ResponseEntity<String> response = globalExceptionHandler.handleAllExceptions(exception);

        assertNotNull(response);
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertEquals("Internal server error", response.getBody());
        assertNotNull(response.getHeaders().getFirst("X-Error-Id"));
    }

    @Test
    void testHandleAllExceptions_NullPointerException() {
        Exception exception = new NullPointerException("Null pointer test");

        ResponseEntity<String> response = globalExceptionHandler.handleAllExceptions(exception);

        assertNotNull(response);
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertEquals("Internal server error", response.getBody());
    }

    @Test
    void testHandleAllExceptions_IllegalArgumentException() {
        Exception exception = new IllegalArgumentException("Invalid argument");

        ResponseEntity<String> response = globalExceptionHandler.handleAllExceptions(exception);

        assertNotNull(response);
        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("Invalid request", response.getBody());
    }

    @Test
    void testHandleAllExceptions_GenericException() {
        Exception exception = new Exception("Generic exception message");

        ResponseEntity<String> response = globalExceptionHandler.handleAllExceptions(exception);

        assertNotNull(response);
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertEquals("Internal server error", response.getBody());
    }

    @Test
    void testHandleAllExceptions_NullMessage() {
        Exception exception = new RuntimeException();

        ResponseEntity<String> response = globalExceptionHandler.handleAllExceptions(exception);

        assertNotNull(response);
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertEquals("Internal server error", response.getBody());
    }

    @Test
    void testHandleMissingResource_ReturnsNotFound() {
        NoResourceFoundException exception = new NoResourceFoundException(HttpMethod.GET, "/missing");

        ResponseEntity<String> response = globalExceptionHandler.handleMissingResource(exception);

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        assertEquals("Resource not found", response.getBody());
    }

    @Test
    void mvcRetainsClientStatusesWithoutExposingExceptionDetails() throws Exception {
        var endpoint = new FailingEndpoint();
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(endpoint)
                .setControllerAdvice(globalExceptionHandler).build();
        Exception[] failures = {
                new org.springframework.security.authentication.BadCredentialsException("private credential"),
                new org.springframework.security.access.AccessDeniedException("private permission"),
                new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND, "private resource"),
                new org.springframework.dao.DataAccessResourceFailureException("private database URI")
        };
        int[] statuses = {401, 403, 404, 503};
        for (int i = 0; i < failures.length; i++) {
            endpoint.failure = failures[i];
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/failure"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().is(statuses[i]))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().exists("X-Error-Id"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                            .string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("private"))));
        }
    }

    @org.springframework.web.bind.annotation.RestController
    static class FailingEndpoint {
        Exception failure;

        @org.springframework.web.bind.annotation.GetMapping("/failure")
        String fail() throws Exception { throw failure; }
    }
}
