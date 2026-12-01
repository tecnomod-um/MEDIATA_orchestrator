package org.taniwha.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.ErrorResponse;
import org.springframework.http.HttpStatusCode;
import org.springframework.dao.DataAccessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.UUID;

@ControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<String> handleMissingResource(NoResourceFoundException ex) {
        return new ResponseEntity<>("Resource not found", HttpStatus.NOT_FOUND);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<String> handleAllExceptions(Exception ex) {
        HttpStatusCode status;
        String message;
        if (ex instanceof AuthenticationException) {
            status = HttpStatus.UNAUTHORIZED; message = "Authentication required";
        } else if (ex instanceof AccessDeniedException) {
            status = HttpStatus.FORBIDDEN; message = "Access denied";
        } else if (ex instanceof ErrorResponse framework) {
            status = framework.getStatusCode();
            HttpStatus standard = HttpStatus.resolve(status.value()); message = standard == null ? "Request failed" : standard.getReasonPhrase();
        } else if (ex instanceof org.taniwha.tools.ToolException tool) {
            status = switch (tool.error().code()) {
                case AUTHENTICATION_REQUIRED -> HttpStatus.UNAUTHORIZED;
                case ACCESS_DENIED, APPROVAL_REQUIRED -> HttpStatus.FORBIDDEN;
                case INVALID_INPUT -> HttpStatus.BAD_REQUEST;
                case NOT_FOUND -> HttpStatus.NOT_FOUND;
                case CONFLICT, IN_PROGRESS, OUTCOME_UNKNOWN -> HttpStatus.CONFLICT;
                case CAPACITY_EXCEEDED -> HttpStatus.TOO_MANY_REQUESTS;
                case DEPENDENCY_UNAVAILABLE, TIMEOUT, RESULT_UNAVAILABLE, CAPABILITY_DISABLED -> HttpStatus.SERVICE_UNAVAILABLE;
                case INVALID_DEPENDENCY_RESPONSE -> HttpStatus.BAD_GATEWAY;
                default -> HttpStatus.INTERNAL_SERVER_ERROR;
            };
            message = tool.error().message();
        } else if (ex instanceof IllegalArgumentException || ex instanceof org.springframework.http.converter.HttpMessageNotReadableException) {
            status = HttpStatus.BAD_REQUEST; message = "Invalid request";
        } else if (ex instanceof DataAccessException || ex instanceof com.mongodb.MongoException) {
            status = HttpStatus.SERVICE_UNAVAILABLE; message = "A required service is unavailable";
        } else {
            status = HttpStatus.INTERNAL_SERVER_ERROR; message = "Internal server error";
        }
        String errorId = UUID.randomUUID().toString();
        if (status.is5xxServerError()) log.error("Request failed errorId={} type={}", errorId, ex.getClass().getName(), ex);
        return ResponseEntity.status(status).header("X-Error-Id", errorId).body(message);
    }
}
