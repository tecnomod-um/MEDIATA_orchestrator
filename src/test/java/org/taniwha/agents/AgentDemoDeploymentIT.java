package org.taniwha.agents;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.*;
import org.springframework.web.client.HttpClientErrorException;
import org.taniwha.config.RestTemplateConfig;
import java.util.Map;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="MEDIATA_AGENT_DEPLOYMENT_SMOKE",matches="true")
class AgentDemoDeploymentIT {
    @Test void predefinedProjectActionCanBeSubmittedPolledAndReadAgain() throws Exception {
        String base="http://localhost:18088/taniwha";
        var http=new RestTemplateConfig().getNodeProxyRestTemplate();
        var json=new ObjectMapper();
        JsonNode login=json.readTree(http.postForObject(base+"/api/user/login",Map.of("username","admin","password","admin"),String.class));
        var headers=new HttpHeaders(); headers.setBearerAuth(login.path("token").asText()); headers.setContentType(MediaType.APPLICATION_JSON);
        JsonNode catalogue=json.readTree(http.exchange(base+"/api/agents/actions",HttpMethod.GET,new HttpEntity<>(headers),String.class).getBody());
        assertThat(catalogue.path("enabled").asBoolean()).isTrue();
        assertThat(catalogue.at("/actions/0/id").asText()).isEqualTo("inspect-project");
        assertThat(catalogue.at("/actions/0/readOnly").asBoolean()).isTrue();
        JsonNode projects=json.readTree(http.exchange(base+"/api/projects/list",HttpMethod.GET,new HttpEntity<>(headers),String.class).getBody());
        assertThat(projects.isArray()).isTrue();
        assertThat(projects.size()).isPositive();
        String project=projects.get(0).path("id").asText();
        assertThat(project).isNotBlank();
        var submitted=http.postForEntity(base+"/api/agents/inspections",new HttpEntity<>(Map.of("projectId",project,"maxNodes",3),headers),String.class);
        assertThat(submitted.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        JsonNode run=json.readTree(submitted.getBody());
        String id=run.path("id").asText();
        long deadline=System.nanoTime()+java.time.Duration.ofSeconds(40).toNanos();
        while("RUNNING".equals(run.path("state").asText()) && System.nanoTime()<deadline) {
            Thread.sleep(100);
            run=json.readTree(http.exchange(base+"/api/agents/inspections/"+id,HttpMethod.GET,new HttpEntity<>(headers),String.class).getBody());
        }
        assertThat(run.path("state").asText()).as("Agent execution: %s",run).isEqualTo("COMPLETED");
        assertThat(run.path("projectId").asText()).isEqualTo(project);
        assertThat(run.path("report").path("messages").size()).isGreaterThanOrEqualTo(9);
        assertThat(run.path("finishedAt").isTextual()).isTrue();
        assertThat(run.at("/progress/events").toString()).contains("ACCEPTED","STARTED","COMPLETED");
        assertThat(run.at("/progress/completedSteps").asInt()).isEqualTo(run.at("/progress/totalSteps").asInt());
        assertThat(run.path("progress").toString()).doesNotContain(login.path("token").asText(),"mediata-task-proof");
        var unchanged=json.readTree(http.exchange(base+"/api/agents/inspections/"+id,HttpMethod.DELETE,new HttpEntity<>(headers),String.class).getBody());
        assertThat(unchanged).isEqualTo(run);
    }

    @Test void authenticatedInspectionUsesRealJadeAndRealLocalTools() throws Exception {
        String base="http://localhost:18088/taniwha";
        var http=new RestTemplateConfig().getNodeProxyRestTemplate();
        var json=new ObjectMapper();
        assertThatThrownBy(()->http.postForObject(base+"/api/agents/demo/inspect",Map.of("maxNodes",1),String.class))
                .isInstanceOfSatisfying(HttpClientErrorException.class,error->assertThat(error.getStatusCode().value()).isIn(401,403));
        JsonNode login=json.readTree(http.postForObject(base+"/api/user/login",Map.of("username","admin","password","admin"),String.class));
        var headers=new HttpHeaders(); headers.setBearerAuth(login.path("token").asText()); headers.setContentType(MediaType.APPLICATION_JSON);
        String previous=null;
        for(int i=0;i<2;i++) {
            String body=http.postForObject(base+"/api/agents/demo/inspect",new HttpEntity<>(Map.of("maxNodes",1),headers),String.class);
            JsonNode report=json.readTree(body);
            assertThat(report.path("state").asText()).as("Agent failures: %s",report.path("failures")).isEqualTo("COMPLETED");
            assertThat(report.path("nodes").size()).isEqualTo(1);
            assertThat(report.at("/nodes/0/metadataAvailable").asBoolean()).isTrue();
            assertThat(report.at("/nodes/0/fdpAvailable").asBoolean()).isTrue();
            assertThat(report.path("messages").size()).isEqualTo(15);
            for(int step=0;step<15;step+=3) {
                assertThat(report.path("messages").get(step).path("performative").asText()).isEqualTo("REQUEST");
                assertThat(report.path("messages").get(step+1).path("performative").asText()).isEqualTo("AGREE");
                assertThat(report.path("messages").get(step+2).path("performative").asText()).isEqualTo("INFORM");
            }
            String conversation=report.path("conversationId").asText();
            assertThat(conversation).isNotBlank().isNotEqualTo(previous); previous=conversation;
            assertThat(body).doesNotContain("mediata-task-proof","kerberosToken","jwtNodeToken","userToken");
        }
        JsonNode capabilities=json.readTree(http.exchange(base+"/api/system/capabilities",HttpMethod.GET,new HttpEntity<>(headers),String.class).getBody());
        assertThat(capabilities.path("hl7fhir").isBoolean()).isTrue();
        JsonNode openapi=json.readTree(http.getForObject(base+"/v3/api-docs",String.class));
        assertThat(openapi.path("paths").has("/api/agents/demo/inspect")).isTrue();
    }
}
