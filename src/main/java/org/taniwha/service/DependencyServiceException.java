package org.taniwha.service;

/** A dependency failure, distinct from a successful lookup with no matches. */
public class DependencyServiceException extends RuntimeException {
    public enum Kind { DISABLED, UNAVAILABLE, INVALID_RESPONSE }

    private final Kind kind;

    public DependencyServiceException(Kind kind) {
        super(switch (kind) {
            case DISABLED -> "The dependency is disabled in this deployment";
            case UNAVAILABLE -> "The dependency is unavailable";
            case INVALID_RESPONSE -> "The dependency returned an invalid response";
        });
        this.kind = kind;
    }

    public Kind getKind() {
        return kind;
    }
}
