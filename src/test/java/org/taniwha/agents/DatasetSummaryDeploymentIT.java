package org.taniwha.agents;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.*;
import org.taniwha.config.RestTemplateConfig;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="MEDIATA_AGENT_DEPLOYMENT_SMOKE",matches="true")
class DatasetSummaryDeploymentIT {
    @Test void localAgentProfilesThenRefinesAReleasedNumericFeatureWithoutTransferringRows() throws Exception {
        String base="http://localhost:18088/taniwha";
        var http=new RestTemplateConfig().getNodeProxyRestTemplate();
        var json=new ObjectMapper();
        JsonNode login=json.readTree(http.postForObject(base+"/api/user/login",Map.of("username","admin","password","admin"),String.class));
        var headers=new HttpHeaders(); headers.setBearerAuth(login.path("token").asText());
        headers.set("Kerberos-TGT",login.path("tgt").asText()); headers.setContentType(MediaType.APPLICATION_JSON);
        var projects=json.readTree(http.exchange(base+"/api/projects/list",HttpMethod.GET,new HttpEntity<>(headers),String.class).getBody());
        String project=null;
        for(var item:projects) if(item.path("nodesCount").asInt()>0) { project=item.path("id").asText(); break; }
        assertThat(project).isNotBlank();
        var choices=json.readTree(http.exchange(base+"/api/agents/summary/datasets?projectId="+project,HttpMethod.GET,new HttpEntity<>(headers),String.class).getBody());
        JsonNode selected=null;
        for(var item:choices) if(item.path("fileName").asText().startsWith("sample_dataset_")) { selected=item; break; }
        assertThat(selected).as("Non-clinical local sample dataset").isNotNull();
        String node=selected.path("nodeId").asText(),file=selected.path("fileName").asText();
        var request=Map.of("projectId",project,"nodeId",node,"fileName",file,"variables",List.of(),"filters",List.of());
        var start=json.readTree(http.postForObject(base+"/api/agents/summaries",new HttpEntity<>(request,headers),String.class));
        JsonNode overview=await(base,start,headers);
        assertThat(overview.path("state").asText()).as("Summary execution: %s",overview).isEqualTo("COMPLETED");
        assertThat(overview.at("/report/messages").size()).isEqualTo(3);
        assertThat(overview.at("/report/filtered").asBoolean()).isFalse();
        assertThat(overview.at("/progress/completedSteps").asInt()).isEqualTo(1);
        assertThat(overview.at("/progress/events").toString()).contains("ACCEPTED","STARTED","COMPLETED");
        JsonNode feature=null;
        for(var item:overview.at("/report/features")) if("continuous".equals(item.path("type").asText())
                && item.path("min").isNumber() && item.path("max").isNumber()) { feature=item; break; }
        assertThat(feature).as("A released numeric feature").isNotNull();
        String name=feature.path("name").asText();
        var refine=Map.of("projectId",project,"nodeId",node,"fileName",file,"variables",List.of(name),
                "filters",List.of(Map.of("feature",name,"comparison","BETWEEN","values",List.of(
                        feature.path("min").decimalValue().toPlainString(),feature.path("max").decimalValue().toPlainString()))));
        var second=json.readTree(http.postForObject(base+"/api/agents/summaries",new HttpEntity<>(refine,headers),String.class));
        var result=await(base,second,headers);
        assertThat(result.path("state").asText()).as("Filtered execution: %s",result).isEqualTo("COMPLETED");
        assertThat(result.at("/report/filtered").asBoolean()).isTrue();
        assertThat(result.at("/report/messages").size()).isEqualTo(6);
        assertThat(result.at("/progress/completedSteps").asInt()).isEqualTo(2);
        assertThat(result.path("progress").toString()).doesNotContain(login.path("token").asText(),login.path("tgt").asText());
        assertThat(result.at("/report/features").size()+result.at("/report/omissions").size()).isEqualTo(1);
        assertThat(result.toString()).doesNotContain("kerberosTgt","userToken","mediata-task-proof","outliers","histogram","categoryCounts");
    }

    private JsonNode await(String base,JsonNode run,HttpHeaders headers) throws Exception {
        var http=new RestTemplateConfig().getNodeProxyRestTemplate(); var json=new ObjectMapper();
        long deadline=System.nanoTime()+Duration.ofSeconds(40).toNanos();
        while("RUNNING".equals(run.path("state").asText()) && System.nanoTime()<deadline) {
            Thread.sleep(100);
            run=json.readTree(http.exchange(base+"/api/agents/summaries/"+run.path("id").asText(),HttpMethod.GET,new HttpEntity<>(headers),String.class).getBody());
        }
        return run;
    }
}
