package org.taniwha.agents.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityFilterAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.*;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.web.cors.CorsConfigurationSource;
import org.taniwha.agents.platform.*;
import org.taniwha.config.WebSecurityConfig;
import org.taniwha.security.JwtRequestFilter;
import org.taniwha.service.ProjectService;
import org.taniwha.tools.*;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(classes=McpHttpTest.App.class,webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties={"mediata.agents.enabled=true","mediata.mcp.enabled=true","server.servlet.context-path=/"})
class McpHttpTest {
    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    String url() { return "http://127.0.0.1:"+port; }
    String auth() { return "Basic "+Base64.getEncoder().encodeToString("tester:local-test".getBytes(java.nio.charset.StandardCharsets.UTF_8)); }

    @Configuration(proxyBeanMethods=false)
    @Import(McpConfiguration.class)
    @ImportAutoConfiguration({ServletWebServerFactoryAutoConfiguration.class,DispatcherServletAutoConfiguration.class,
            WebMvcAutoConfiguration.class,JacksonAutoConfiguration.class,SecurityAutoConfiguration.class,SecurityFilterAutoConfiguration.class})
    static class App {
        @Bean McpProtocolTest.FixtureTools provider() { return new McpProtocolTest.FixtureTools(); }
        @Bean ToolAccess access() { return new ToolAccess(null,null); }
        @Bean ToolAvailability availability() {
            var value=mock(ToolAvailability.class); when(value.enabled(any())).thenReturn(true); return value;
        }
        @Bean ToolCatalog catalog(McpProtocolTest.FixtureTools provider,ToolAvailability availability) { return new ToolCatalog(List.of(provider),availability); }
        @Bean SpecialistRolePolicy roles(ToolCatalog catalog) { return new SpecialistRolePolicy(catalog); }
        @Bean LocalValidatorFactoryBean validator() { return new LocalValidatorFactoryBean(); }
        @Bean AgentToolBridge bridge(ToolCatalog catalog,McpProtocolTest.FixtureTools provider,SpecialistRolePolicy roles,
                                      ObjectMapper json,LocalValidatorFactoryBean validator,ToolAccess access) {
            return new AgentToolBridge(catalog,List.of(provider),roles,json,validator,access,mock(ProjectService.class));
        }
        @Bean CorsConfigurationSource corsConfigurationSource() { return new WebSecurityConfig(mock(JwtRequestFilter.class)).corsConfigurationSource(); }
        @Bean UserDetailsService users() {
            return new InMemoryUserDetailsManager(User.withUsername("tester").password("{noop}local-test").roles("ADMIN").build());
        }
        @Bean SecurityFilterChain security(HttpSecurity http) throws Exception {
            return http.cors(Customizer.withDefaults()).csrf(AbstractHttpConfigurer::disable)
                    .authorizeHttpRequests(a->a.anyRequest().authenticated()).httpBasic(Customizer.withDefaults()).build();
        }
    }

    @Test void actualHttpSdkClientInitializesDiscoversAndCallsTheExistingTypedService() {
        var transport=HttpClientStreamableHttpTransport.builder(url()).endpoint("/api/mcp")
                .openConnectionOnStartup(false).customizeRequest(request->request.header("Authorization",auth())
                        .header("Origin","http://localhost:3000")).build();
        try(var client=McpClient.sync(transport).requestTimeout(Duration.ofSeconds(5)).build()) {
            assertThat(client.initialize().serverInfo().name()).isEqualTo("mediata-tools");
            assertThat(client.listTools().tools()).extracting(McpSchema.Tool::name).contains("schema.get","schema.save");
            var arguments=Map.<String,Object>of("input",Map.of("value","http"),"scope",Map.of("kind","GLOBAL"));
            var result=client.callTool(new McpSchema.CallToolRequest("schema.get",arguments));
            assertThat(result.isError()).isFalse();
            assertThat(json.valueToTree(result.structuredContent()).path("result").path("value").asText()).isEqualTo("tester:http");
            var denied=client.callTool(new McpSchema.CallToolRequest("schema.save",arguments));
            assertThat(denied.isError()).isTrue();
            assertThat(json.valueToTree(denied.structuredContent()).path("error").path("code").asText()).isEqualTo("APPROVAL_REQUIRED");
        }
    }

    @Test void anonymousAndUntrustedBrowserOriginsAreRejected() throws Exception {
        var request=HttpRequest.newBuilder(URI.create(url()+"/api/mcp")).header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"));
        var http=HttpClient.newHttpClient();
        assertThat(http.send(request.build(),HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);
        request.header("Authorization",auth()).header("Origin","https://untrusted.invalid");
        assertThat(http.send(request.build(),HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);
    }

    @Test void disabledAgentsOrMcpDoNotCreateAnyMcpEndpoint() {
        for(var properties:List.of(new String[]{"mediata.agents.enabled=false"},
                new String[]{"mediata.agents.enabled=true","mediata.mcp.enabled=false"})) {
            new ApplicationContextRunner().withUserConfiguration(McpConfiguration.class).withPropertyValues(properties)
                    .run(context->assertThat(context).doesNotHaveBean(McpAgentClient.class));
        }
    }
}
