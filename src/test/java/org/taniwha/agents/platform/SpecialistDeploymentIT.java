package org.taniwha.agents.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.*;
import org.taniwha.config.RestTemplateConfig;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="MEDIATA_AGENT_DEPLOYMENT_SMOKE",matches="true")
class SpecialistDeploymentIT {
    private final String base="http://localhost:18088/taniwha";
    private final org.springframework.web.client.RestTemplate http=new RestTemplateConfig().getNodeProxyRestTemplate();
    private final ObjectMapper json=new ObjectMapper();

    @Test void realSpecialistsUseExistingServicesAndOnlyExplicitlyApprovedDisposableNodeWrites() throws Exception {
        var login=json.readTree(http.postForObject(base+"/api/user/login",Map.of("username","admin","password","admin"),String.class));
        var headers=new HttpHeaders(); headers.setBearerAuth(login.path("token").asText());
        headers.set("Kerberos-TGT",login.path("tgt").asText()); headers.setContentType(MediaType.APPLICATION_JSON);
        var capabilities=json.readTree(http.exchange(base+"/api/agents/capabilities",HttpMethod.GET,new HttpEntity<>(headers),String.class).getBody());
        assertThat(capabilities.path("enabled").asBoolean()).isTrue();
        assertThat(capabilities.path("specialists").size()).isEqualTo(8);
        int toolCount=0; for(var specialist:capabilities.path("specialists")) toolCount+=specialist.path("tools").size();
        assertThat(toolCount).isEqualTo(47);
        var projects=json.readTree(http.exchange(base+"/api/projects/list",HttpMethod.GET,new HttpEntity<>(headers),String.class).getBody());
        String project=null;
        for(var item:projects) if(item.path("nodesCount").asInt()>0) { project=item.path("id").asText(); break; }
        assertThat(project).isNotBlank();
        var nodes=json.readTree(http.exchange(base+"/nodes/connect/list?projectId="+project,HttpMethod.GET,new HttpEntity<>(headers),String.class).getBody());
        assertThat(nodes.size()).isPositive(); String node=nodes.get(0).path("nodeId").asText();
        var scope=Map.of("kind","PROJECT","projectId",project);
        var reference=Map.of("nodeId",node,"projectId",project);
        var read=propose(scope,List.of(step("system.capabilities",Map.of()),step("nodes.health",reference),
                step("schema.get",Map.of()),step("provenance.export",Map.of("projectId",project))),headers);
        assertThat(read.path("state").asText()).isEqualTo("AWAITING_CONFIRMATION");
        var completed=run(read,headers);
        assertThat(completed.path("state").asText()).as("Read plan: %s",completed).isEqualTo("COMPLETED");
        assertThat(completed.at("/report/steps").size()).isEqualTo(4);
        assertThat(completed.at("/report/messages").size()).isEqualTo(12);
        assertThat(run(read,headers)).isEqualTo(completed);

        String name="agent-specialist-smoke-"+UUID.randomUUID()+".csv";
        String stored=name.substring(0,name.length()-4)+"_elements.csv";
        var file=Map.of("node",reference,"category","DATASET_ELEMENTS","name",stored);
        boolean cleanup=true;
        try {
            var write=propose(scope,List.of(step("node_files.save_elements",Map.of("node",reference,"fileName",name,
                            "csvData","column,dataType\nExample,Integer\n")),
                    step("node_files.read_elements",file),step("node_files.delete",file)),headers);
            assertThat(write.path("state").asText()).isEqualTo("AWAITING_CONFIRMATION");
            var result=run(write,headers);
            assertThat(result.path("state").asText()).as("Disposable file plan: %s",result).isEqualTo("COMPLETED");
            assertThat(result.at("/report/steps/1/result/content").asText()).contains("Example");
            assertThat(result.at("/report/steps/2/result/completed").asBoolean()).isTrue();
            assertThat(result.at("/report/messages").size()).isEqualTo(9);
            assertThat(run(write,headers)).isEqualTo(result);
            assertThat(result.toString()).doesNotContain(login.path("token").asText(),login.path("tgt").asText(),"mediata-task-proof");
            cleanup=false;
        } finally {
            if(cleanup) try { run(propose(scope,List.of(step("node_files.delete",file)),headers),headers); }
            catch(Exception ignored) { /* Only this UUID-named disposable element file can be affected. */ }
        }
    }
    private Map<String,Object> step(String tool,Object input) { return Map.of("tool",tool,"version",1,"input",input); }
    private JsonNode propose(Object scope,Object steps,HttpHeaders headers) throws Exception {
        return json.readTree(http.postForObject(base+"/api/agents/plans",new HttpEntity<>(Map.of("scope",scope,"steps",steps),headers),String.class));
    }
    private JsonNode run(JsonNode proposal,HttpHeaders headers) throws Exception {
        var result=json.readTree(http.postForObject(base+"/api/agents/plans/"+proposal.path("id").asText()+"/run",
                new HttpEntity<>(Map.of("fingerprint",proposal.path("fingerprint").asText()),headers),String.class));
        long deadline=System.nanoTime()+Duration.ofSeconds(40).toNanos();
        while("RUNNING".equals(result.path("state").asText()) && System.nanoTime()<deadline) {
            Thread.sleep(100);
            result=json.readTree(http.exchange(base+"/api/agents/plans/"+proposal.path("id").asText(),HttpMethod.GET,new HttpEntity<>(headers),String.class).getBody());
        }
        return result;
    }
}
