package org.taniwha.security;

import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.MalformedJwtException;
import io.jsonwebtoken.security.SignatureException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.context.ApplicationContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.test.util.ReflectionTestUtils;
import org.taniwha.service.UserService;
import org.taniwha.util.JwtTokenUtil;

import java.io.IOException;
import java.util.Collections;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.anyInt;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.assertThat;

class JwtRequestFilterTest {

    @Mock
    private JwtTokenUtil jwtTokenUtil;

    @Mock
    private ApplicationContext applicationContext;

    @Mock
    private HttpServletRequest request;

    @Mock
    private HttpServletResponse response;

    @Mock
    private FilterChain filterChain;

    @Mock
    private UserService userService;

    @Mock
    private UserDetails userDetails;

    private JwtRequestFilter jwtRequestFilter;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        jwtRequestFilter = new JwtRequestFilter(jwtTokenUtil, applicationContext);
        ReflectionTestUtils.setField(jwtRequestFilter, "jwtFilterEnabled", true);
        when(jwtTokenUtil.isUserAccessToken(anyString())).thenReturn(true);
        SecurityContextHolder.clearContext();
    }

    @Test
    void mcpChallengesMissingAndInvalidTokensWithoutAnErrorRedispatch() throws Exception {
        when(jwtTokenUtil.getUsernameFromToken("broken")).thenThrow(new MalformedJwtException("Invalid token"));
        for(String context:java.util.List.of("","/taniwha")) {
            for(boolean invalid:java.util.List.of(false,true)) {
                var mcp=new org.springframework.mock.web.MockHttpServletRequest("POST",context+"/api/mcp");
                mcp.setContextPath(context);
                if(invalid) mcp.addHeader("Authorization","Bearer broken");
                var result=new org.springframework.mock.web.MockHttpServletResponse();
                jwtRequestFilter.doFilterInternal(mcp,result,filterChain);
                assertThat(result.getStatus()).isEqualTo(401);
                assertThat(result.getHeader("WWW-Authenticate")).isEqualTo("Bearer realm=\"MEDIATA\"");
                assertThat(result.getErrorMessage()).isNull();
            }
        }
        verifyNoInteractions(filterChain);
    }

    @Test
    void asyncRedispatchReauthenticatesAndDoesNotTrustAnEarlierDispatch() throws Exception {
        var async=new org.springframework.mock.web.MockHttpServletRequest("POST","/api/agents/demo/inspect");
        async.setDispatcherType(jakarta.servlet.DispatcherType.ASYNC);
        async.addHeader("Authorization","Bearer valid-token");
        when(jwtTokenUtil.getUsernameFromToken("valid-token")).thenReturn("alice");
        when(applicationContext.getBean(UserService.class)).thenReturn(userService);
        when(userService.loadUserByUsername("alice")).thenReturn(userDetails);
        when(userDetails.getUsername()).thenReturn("alice");
        when(userDetails.getAuthorities()).thenReturn(Collections.emptyList());
        when(jwtTokenUtil.validateToken("valid-token","alice")).thenReturn(true);
        try {
            jwtRequestFilter.doFilter(async,response,filterChain);
            verify(filterChain).doFilter(async,response);
            assertThat(SecurityContextHolder.getContext().getAuthentication().getName()).isEqualTo("alice");
            SecurityContextHolder.clearContext(); clearInvocations(filterChain,response);
            when(jwtTokenUtil.validateToken("valid-token","alice")).thenReturn(false);
            jwtRequestFilter.doFilter(async,response,filterChain);
            verify(filterChain).doFilter(async,response);
            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
            verify(jwtTokenUtil,times(2)).validateToken("valid-token","alice");
        } finally { SecurityContextHolder.clearContext(); }
    }

    @Test
    void testDoFilterInternal_FilterDisabledBypassesAuthentication() throws ServletException, IOException {
        ReflectionTestUtils.setField(jwtRequestFilter, "jwtFilterEnabled", false);

        jwtRequestFilter.doFilterInternal(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
        verifyNoInteractions(jwtTokenUtil, applicationContext, userService);
    }

    @Test
    void testDoFilterInternal_ExemptedLoginEndpoint() throws ServletException, IOException {
        when(request.getRequestURI()).thenReturn("/taniwha/api/user/login");

        jwtRequestFilter.doFilterInternal(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
        verify(request, never()).getHeader(anyString());
    }

    @Test
    void testDoFilterInternal_ExemptedRegisterEndpoint() throws ServletException, IOException {
        when(request.getRequestURI()).thenReturn("/taniwha/api/user/register");

        jwtRequestFilter.doFilterInternal(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
        verify(request, never()).getHeader(anyString());
    }

    @Test
    void testDoFilterInternal_ExemptedErrorEndpoint() throws ServletException, IOException {
        when(request.getRequestURI()).thenReturn("/taniwha/api/error/logs");

        jwtRequestFilter.doFilterInternal(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
        verify(request, never()).getHeader(anyString());
    }

    @Test
    void testDoFilterInternal_ExemptedNodeDeregisterEndpoint() throws ServletException, IOException {
        when(request.getRequestURI()).thenReturn("/taniwha/nodes/deregister");

        jwtRequestFilter.doFilterInternal(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
        verify(request, never()).getHeader(anyString());
    }

    @Test
    void testDoFilterInternal_ApiDocumentationEndpointsAreExempted() throws ServletException, IOException {
        String[] documentationPaths = {
                "/taniwha/v3/api-docs",
                "/taniwha/v3/api-docs.yaml",
                "/taniwha/swagger-ui.html",
                "/taniwha/swagger-ui/index.html"
        };

        for (String path : documentationPaths) {
            HttpServletRequest documentationRequest = mock(HttpServletRequest.class);
            HttpServletResponse documentationResponse = mock(HttpServletResponse.class);
            FilterChain documentationChain = mock(FilterChain.class);
            when(documentationRequest.getRequestURI()).thenReturn(path);

            jwtRequestFilter.doFilterInternal(
                    documentationRequest,
                    documentationResponse,
                    documentationChain
            );

            verify(documentationChain).doFilter(documentationRequest, documentationResponse);
            verify(documentationRequest, never()).getHeader(anyString());
        }
    }

    @Test
    void testDoFilterInternal_NoAuthorizationHeader() throws ServletException, IOException {
        when(request.getRequestURI()).thenReturn("/taniwha/api/nodes");
        when(request.getHeader("Authorization")).thenReturn(null);

        jwtRequestFilter.doFilterInternal(request, response, filterChain);

        verify(response).sendError(eq(HttpServletResponse.SC_UNAUTHORIZED), anyString());
        verify(filterChain, never()).doFilter(any(), any());
    }

    @Test
    void testDoFilterInternal_InvalidBearerToken() throws ServletException, IOException {
        when(request.getRequestURI()).thenReturn("/taniwha/api/nodes");
        when(request.getHeader("Authorization")).thenReturn("InvalidToken");

        jwtRequestFilter.doFilterInternal(request, response, filterChain);

        verify(response).sendError(eq(HttpServletResponse.SC_UNAUTHORIZED), anyString());
        verify(filterChain, never()).doFilter(any(), any());
    }

    @Test
    void testDoFilterInternal_ValidToken() throws ServletException, IOException {
        String token = "validToken";
        String username = "testuser";

        when(request.getRequestURI()).thenReturn("/taniwha/api/nodes");
        when(request.getHeader("Authorization")).thenReturn("Bearer " + token);
        when(jwtTokenUtil.getUsernameFromToken(token)).thenReturn(username);
        when(applicationContext.getBean(UserService.class)).thenReturn(userService);
        when(userService.loadUserByUsername(username)).thenReturn(userDetails);
        when(userDetails.getUsername()).thenReturn(username);
        when(userDetails.getAuthorities()).thenReturn(Collections.emptyList());
        when(jwtTokenUtil.validateToken(token, username)).thenReturn(true);

        jwtRequestFilter.doFilterInternal(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
        verify(jwtTokenUtil).getUsernameFromToken(token);
        verify(jwtTokenUtil).validateToken(token, username);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication().getName()).isEqualTo(username);
    }

    @Test
    void testDoFilterInternal_WhenAuthenticationAlreadyExists_skipsUserLookup() throws ServletException, IOException {
        String token = "validToken";
        String username = "testuser";

        SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("existing", null, Collections.emptyList())
        );

        when(request.getRequestURI()).thenReturn("/taniwha/api/nodes");
        when(request.getHeader("Authorization")).thenReturn("Bearer " + token);
        when(jwtTokenUtil.getUsernameFromToken(token)).thenReturn(username);

        jwtRequestFilter.doFilterInternal(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
        verify(applicationContext, never()).getBean(UserService.class);
    }

    @Test
    void testDoFilterInternal_ExpiredToken() throws ServletException, IOException {
        String token = "expiredToken";

        when(request.getRequestURI()).thenReturn("/taniwha/api/nodes");
        when(request.getHeader("Authorization")).thenReturn("Bearer " + token);
        when(jwtTokenUtil.getUsernameFromToken(token)).thenThrow(new ExpiredJwtException(null, null, "Token expired"));

        jwtRequestFilter.doFilterInternal(request, response, filterChain);

        verify(response).sendError(eq(HttpServletResponse.SC_UNAUTHORIZED), anyString());
        verify(response).setHeader("X-Token-Expired", "true");
        verify(filterChain, never()).doFilter(any(), any());
    }

    @Test
    void expiredSignedTokenPreservesSessionExpiryHeader() throws ServletException, IOException {
        JwtTokenUtil realTokens = new JwtTokenUtil();
        ReflectionTestUtils.setField(realTokens, "secret", "local-test-signing-key-with-at-least-32-bytes");
        ReflectionTestUtils.setField(realTokens, "expiration", -60L);
        JwtRequestFilter filter = new JwtRequestFilter(realTokens, applicationContext);
        ReflectionTestUtils.setField(filter, "jwtFilterEnabled", true);
        when(request.getRequestURI()).thenReturn("/taniwha/api/projects/list");
        when(request.getHeader("Authorization")).thenReturn("Bearer " + realTokens.generateToken("admin"));

        filter.doFilterInternal(request, response, filterChain);

        verify(response).setHeader("X-Token-Expired", "true");
        verify(response).sendError(eq(HttpServletResponse.SC_UNAUTHORIZED), anyString());
        verify(filterChain, never()).doFilter(any(), any());
        verifyNoInteractions(applicationContext);
    }

    @Test
    void wrongPurposeTokenRemainsRejected() throws ServletException, IOException {
        when(request.getRequestURI()).thenReturn("/taniwha/api/projects/list");
        when(request.getHeader("Authorization")).thenReturn("Bearer wrongPurpose");
        when(jwtTokenUtil.getUsernameFromToken("wrongPurpose")).thenReturn("admin");
        when(jwtTokenUtil.isUserAccessToken("wrongPurpose")).thenReturn(false);

        jwtRequestFilter.doFilterInternal(request, response, filterChain);

        verify(response).sendError(HttpServletResponse.SC_UNAUTHORIZED, "Invalid token purpose");
        verify(filterChain, never()).doFilter(any(), any());
        verifyNoInteractions(applicationContext);
    }

    @Test
    void testDoFilterInternal_MalformedToken() throws ServletException, IOException {
        String token = "malformedToken";

        when(request.getRequestURI()).thenReturn("/taniwha/api/nodes");
        when(request.getHeader("Authorization")).thenReturn("Bearer " + token);
        when(jwtTokenUtil.getUsernameFromToken(token)).thenThrow(new MalformedJwtException("Malformed token"));

        jwtRequestFilter.doFilterInternal(request, response, filterChain);

        verify(response).sendError(eq(HttpServletResponse.SC_UNAUTHORIZED), anyString());
        verify(filterChain, never()).doFilter(any(), any());
    }

    @Test
    void testDoFilterInternal_InvalidSignature() throws ServletException, IOException {
        String token = "invalidSignatureToken";

        when(request.getRequestURI()).thenReturn("/taniwha/api/nodes");
        when(request.getHeader("Authorization")).thenReturn("Bearer " + token);
        when(jwtTokenUtil.getUsernameFromToken(token)).thenThrow(new SignatureException("Invalid signature"));

        jwtRequestFilter.doFilterInternal(request, response, filterChain);

        verify(response).sendError(eq(HttpServletResponse.SC_UNAUTHORIZED), anyString());
        verify(filterChain, never()).doFilter(any(), any());
    }

    @Test
    void testDoFilterInternal_IllegalArgumentException() throws ServletException, IOException {
        String token = "invalidToken";

        when(request.getRequestURI()).thenReturn("/taniwha/api/nodes");
        when(request.getHeader("Authorization")).thenReturn("Bearer " + token);
        when(jwtTokenUtil.getUsernameFromToken(token)).thenThrow(new IllegalArgumentException("Invalid token"));

        jwtRequestFilter.doFilterInternal(request, response, filterChain);

        verify(response).sendError(eq(HttpServletResponse.SC_UNAUTHORIZED), anyString());
        verify(filterChain, never()).doFilter(any(), any());
    }

    @Test
    void testDoFilterInternal_UserNotFound() throws ServletException, IOException {
        String token = "validToken";
        String username = "nonexistentuser";

        when(request.getRequestURI()).thenReturn("/taniwha/api/nodes");
        when(request.getHeader("Authorization")).thenReturn("Bearer " + token);
        when(jwtTokenUtil.getUsernameFromToken(token)).thenReturn(username);
        when(applicationContext.getBean(UserService.class)).thenReturn(userService);
        when(userService.loadUserByUsername(username)).thenThrow(new UsernameNotFoundException("User not found"));

        jwtRequestFilter.doFilterInternal(request, response, filterChain);

        verify(response).sendError(eq(HttpServletResponse.SC_UNAUTHORIZED), anyString());
        verify(filterChain, never()).doFilter(any(), any());
    }

    @Test
    void testDoFilterInternal_TokenValidationFails() throws ServletException, IOException {
        String token = "invalidToken";
        String username = "testuser";

        when(request.getRequestURI()).thenReturn("/taniwha/api/nodes");
        when(request.getHeader("Authorization")).thenReturn("Bearer " + token);
        when(jwtTokenUtil.getUsernameFromToken(token)).thenReturn(username);
        when(applicationContext.getBean(UserService.class)).thenReturn(userService);
        when(userService.loadUserByUsername(username)).thenReturn(userDetails);
        when(userDetails.getUsername()).thenReturn(username);
        when(jwtTokenUtil.validateToken(token, username)).thenReturn(false);

        jwtRequestFilter.doFilterInternal(request, response, filterChain);

        // Token validation fails but we still continue - Spring Security will handle unauthorized
        verify(filterChain).doFilter(request, response);
        verify(jwtTokenUtil).validateToken(token, username);
        // No error is sent for invalid token - Spring Security handles it
        verify(response, never()).sendError(anyInt(), anyString());
    }
}
