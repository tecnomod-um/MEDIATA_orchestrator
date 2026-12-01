package org.taniwha.tools;

import java.util.UUID;

public class ToolException extends RuntimeException {
    private final ToolError error;

    public ToolException(ToolError error) { super(error.message()); this.error = error; }
    public ToolException(ToolError.Code code, String message, ToolError.Retry retry, ToolError.Outcome outcome) {
        this(new ToolError(code, message, retry, outcome, UUID.randomUUID().toString()));
    }
    public ToolError error() { return error; }
}
