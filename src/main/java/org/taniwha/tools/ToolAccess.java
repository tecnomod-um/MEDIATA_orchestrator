package org.taniwha.tools;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.taniwha.service.ProjectService;
import org.taniwha.service.UserService;

@Component
public class ToolAccess {
    private final UserService users;
    private final ProjectService projects;
    private final AuthenticationTrustResolverImpl trust = new AuthenticationTrustResolverImpl();

    public ToolAccess(UserService users, ProjectService projects) {
        this.users = users;
        this.projects = projects;
    }

    /** Authentication must come from the trusted host, never from deserialized tool arguments. */
    public void requireUser(Authentication caller) {
        if (caller == null || !caller.isAuthenticated() || trust.isAnonymous(caller)
                || caller.getName() == null || caller.getName().isBlank()) {
            throw new AuthenticationCredentialsNotFoundException("Tool invocation requires an authenticated user");
        }
    }

    public boolean isAdmin(Authentication caller) {
        requireUser(caller);
        return caller.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }

    public void requireAdmin(Authentication caller) {
        if (!isAdmin(caller)) throw new AccessDeniedException("Administrator access is required");
    }

    public boolean canAccessNode(Authentication caller, String nodeId) {
        requireUser(caller);
        return nodeId != null && !nodeId.isBlank() && users.userHasAccessToNode(caller.getName(), nodeId);
    }

    public void requireNode(Authentication caller, String nodeId) {
        if (!canAccessNode(caller, nodeId)) throw new AccessDeniedException("Node access denied");
    }

    public void requireProjectNode(Authentication caller, String projectId, String nodeId) {
        requireNode(caller, nodeId);
        if (projectId != null && !projects.getProjectNodeIds(projectId).contains(nodeId)) {
            throw new AccessDeniedException("Node is not part of this project");
        }
    }
}
