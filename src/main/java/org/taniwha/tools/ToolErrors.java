package org.taniwha.tools;

import org.springframework.dao.DataAccessException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.ErrorResponse;

import java.util.UUID;

public final class ToolErrors {
    private ToolErrors() { }

    public static ToolException classify(Throwable failure, boolean mutationStarted) {
        if (failure instanceof ToolException known) return known;
        ToolError.Code code;
        String message;
        boolean uncertain = false;
        if (failure instanceof AuthenticationException) {
            code = ToolError.Code.AUTHENTICATION_REQUIRED; message = "Authentication is required";
        } else if (failure instanceof AccessDeniedException) {
            code = ToolError.Code.ACCESS_DENIED; message = "This operation is not authorized";
        } else if (failure instanceof org.taniwha.service.DependencyServiceException dependency) {
            code = switch (dependency.getKind()) {
                case DISABLED -> ToolError.Code.CAPABILITY_DISABLED;
                case UNAVAILABLE -> ToolError.Code.DEPENDENCY_UNAVAILABLE;
                case INVALID_RESPONSE -> ToolError.Code.INVALID_DEPENDENCY_RESPONSE;
            };
            message = dependency.getMessage();
            uncertain = mutationStarted;
        } else if (failure instanceof IllegalArgumentException) {
            code = ToolError.Code.INVALID_INPUT; message = "The tool input is invalid";
        } else if (failure instanceof NodeToolClient.NodeToolException node) {
            code = switch (node.status()) {
                case 400, 422 -> ToolError.Code.INVALID_INPUT;
                case 401 -> ToolError.Code.AUTHENTICATION_REQUIRED;
                case 403 -> ToolError.Code.ACCESS_DENIED;
                case 404, 410 -> ToolError.Code.NOT_FOUND;
                case 409 -> ToolError.Code.CONFLICT;
                case 429 -> ToolError.Code.CAPACITY_EXCEEDED;
                case 504 -> ToolError.Code.TIMEOUT;
                default -> ToolError.Code.DEPENDENCY_UNAVAILABLE;
            };
            message = "The node operation could not be completed";
            uncertain = mutationStarted && node.status() >= 500;
        } else if (failure instanceof ErrorResponse response) {
            code = switch (response.getStatusCode().value()) {
                case 401 -> ToolError.Code.AUTHENTICATION_REQUIRED;
                case 403 -> ToolError.Code.ACCESS_DENIED;
                case 404 -> ToolError.Code.NOT_FOUND;
                case 400, 422 -> ToolError.Code.INVALID_INPUT;
                case 409 -> ToolError.Code.CONFLICT;
                default -> ToolError.Code.DEPENDENCY_UNAVAILABLE;
            };
            message = "The requested operation was rejected";
            uncertain = mutationStarted && response.getStatusCode().is5xxServerError();
        } else if (failure instanceof DataAccessException || failure instanceof com.mongodb.MongoException) {
            code = ToolError.Code.DEPENDENCY_UNAVAILABLE; message = "Tool state storage is unavailable";
            uncertain = mutationStarted;
        } else {
            code = ToolError.Code.INTERNAL_ERROR; message = "The tool operation failed"; uncertain = mutationStarted;
        }
        if (uncertain) return new ToolException(ToolError.Code.OUTCOME_UNKNOWN,
                "Execution may have completed; reconcile the outcome before submitting another request",
                ToolError.Retry.RECONCILE_FIRST, ToolError.Outcome.UNKNOWN);
        ToolError.Retry retry = switch (code) {
            case DEPENDENCY_UNAVAILABLE, TIMEOUT, CAPACITY_EXCEEDED -> ToolError.Retry.SAFE_TO_RETRY;
            default -> ToolError.Retry.NEVER;
        };
        return new ToolException(new ToolError(code, message, retry, ToolError.Outcome.NOT_STARTED, UUID.randomUUID().toString()));
    }
}
