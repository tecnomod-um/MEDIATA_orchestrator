package org.taniwha.security;

import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.MalformedJwtException;
import io.jsonwebtoken.security.SignatureException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationContext;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.taniwha.service.UserService;
import org.taniwha.util.JwtTokenUtil;

import java.io.IOException;

@Component
public class JwtRequestFilter extends OncePerRequestFilter {

    private static final Logger filterLogger = LoggerFactory.getLogger(JwtRequestFilter.class);
    private final JwtTokenUtil jwtTokenUtil;
    private final ApplicationContext applicationContext;

    @Value("${jwt.filter.enabled:true}")
    private boolean jwtFilterEnabled;

    public JwtRequestFilter(JwtTokenUtil jwtTokenUtil, ApplicationContext applicationContext) {
        this.jwtTokenUtil = jwtTokenUtil;
        this.applicationContext = applicationContext;
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        // Stateless async MVC responses need their own authenticated security context.
        return false;
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response, @NonNull FilterChain chain)
            throws ServletException, IOException {

        // Skip JWT authentication if disabled (e.g., in tests)
        if (!jwtFilterEnabled) {
            chain.doFilter(request, response);
            return;
        }

        // Allow requests to log in and register endpoints to bypass the filter
        if (isExemptedEndpoint(request)) {
            chain.doFilter(request, response);
            return;
        }

        String jwtToken = extractJwtToken(request, response);
        if (jwtToken == null) return;

        String username = validateTokenAndExtractUsername(request, jwtToken, response);
        if (username == null) return;

        if (!jwtTokenUtil.isUserAccessToken(jwtToken)) {
            filterLogger.warn("JWT token is not scoped for central user access");
            unauthorized(request, response, "Invalid token purpose");
            return;
        }

        if (!authenticateUser(request, response, jwtToken, username)) return;

        chain.doFilter(request, response);
    }

    private boolean isExemptedEndpoint(HttpServletRequest request) {
        String requestUri = request.getRequestURI();
        String contextPath = request.getContextPath();
        String path = contextPath != null && !contextPath.isEmpty() && requestUri.startsWith(contextPath)
                ? requestUri.substring(contextPath.length())
                : requestUri;
        if (path.startsWith("/taniwha/")) {
            path = path.substring("/taniwha".length());
        }

        return path.startsWith("/actuator/health")
                || path.startsWith("/actuator/info")
                || path.equals("/api/user/login")
                || path.equals("/api/user/register")
                || path.startsWith("/api/error")
                || path.equals("/nodes/register")
                || path.equals("/nodes/heartbeat")
                || path.equals("/nodes/provenance/batch")
                || path.equals("/nodes/secure-pool/roster")
                || path.equals("/nodes/deregister")
                || path.startsWith("/v3/api-docs")
                || path.equals("/swagger-ui.html")
                || path.startsWith("/swagger-ui/");
    }

    private String extractJwtToken(HttpServletRequest request, HttpServletResponse response) throws IOException {
        final String requestTokenHeader = request.getHeader("Authorization");

        if (requestTokenHeader != null && requestTokenHeader.startsWith("Bearer "))
            return requestTokenHeader.substring(7);
        else {
            filterLogger.warn("JWT Token does not begin with Bearer String");
            unauthorized(request, response, "JWT Token does not begin with Bearer String");
            return null;
        }
    }

    private String validateTokenAndExtractUsername(HttpServletRequest request, String jwtToken, HttpServletResponse response) throws IOException {
        try {
            return jwtTokenUtil.getUsernameFromToken(jwtToken);
        } catch (IllegalArgumentException e) {
            filterLogger.warn("Unable to get JWT Token: {}", e.getMessage());
            unauthorized(request, response, "Unable to get JWT Token");
        } catch (ExpiredJwtException e) {
            filterLogger.warn("JWT Token has expired");
            response.setHeader("X-Token-Expired", "true");
            unauthorized(request, response, "JWT Token has expired");
        } catch (SignatureException e) {
            filterLogger.warn("Invalid JWT Signature");
            unauthorized(request, response, "Invalid JWT Signature");
        } catch (MalformedJwtException e) {
            filterLogger.warn("Malformed JWT Token");
            unauthorized(request, response, "Malformed JWT Token");
        }
        return null;
    }

    private boolean authenticateUser(HttpServletRequest request, HttpServletResponse response, String jwtToken, String username)
            throws IOException {
        if (username != null && SecurityContextHolder.getContext().getAuthentication() == null) {
            UserService userService = applicationContext.getBean(UserService.class);
            try {
                UserDetails userDetails = userService.loadUserByUsername(username);
                if (jwtTokenUtil.validateToken(jwtToken, userDetails.getUsername())) {
                    UsernamePasswordAuthenticationToken authenticationToken =
                            new UsernamePasswordAuthenticationToken(userDetails, null, userDetails.getAuthorities());
                    authenticationToken.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                    SecurityContextHolder.getContext().setAuthentication(authenticationToken);
                    return true;
                } else {
                    // Token validation failed - don't authenticate but don't send error
                    // (let Spring Security handle it)
                    return true;
                }
            } catch (UsernameNotFoundException e) {
                filterLogger.warn("User not found: {}", username);
                unauthorized(request, response, "User not found");
                return false;
            }
        }
        return true;
    }

    private void unauthorized(HttpServletRequest request, HttpServletResponse response, String message) throws IOException {
        String context = request.getContextPath();
        String path = (context == null ? "" : context) + "/api/mcp";
        if (path.equals(request.getRequestURI())) {
            response.setHeader("WWW-Authenticate", "Bearer realm=\"MEDIATA\"");
            // Avoid an /error redispatch replacing the MCP authentication challenge.
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        } else {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED, message);
        }
    }
}
