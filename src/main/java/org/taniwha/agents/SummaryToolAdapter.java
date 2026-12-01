package org.taniwha.agents;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.taniwha.tools.*;
import org.taniwha.tools.dto.NodeToolContracts.*;

import java.time.Duration;

/** Async node-job handling is programmatic; agents cannot select or consume arbitrary job IDs. */
@Component
@ConditionalOnProperty(name = "mediata.agents.enabled", havingValue = "true")
public class SummaryToolAdapter {
    private final NodeDatasetTools datasets;
    public SummaryToolAdapter(NodeDatasetTools datasets) { this.datasets=datasets; }

    JsonNode execute(ToolCallContext context, AgentContracts.Command command) throws InterruptedException {
        Node node;
        ProcessingResult started;
        if (command instanceof AgentContracts.SummaryProfile profile) {
            node=profile.request().node(); started=datasets.profile(context,profile.request());
        } else if (command instanceof AgentContracts.SummaryFilter filter) {
            node=filter.request().node(); started=datasets.filter(context,filter.request());
        } else throw new IllegalArgumentException("An aggregate command is required");
        if (!started.accepted()) return started.result();
        var job=new JobQuery(node,JobKind.DISCOVERY,started.jobId());
        boolean finished=false;
        try {
            for (int attempt=0;attempt<120;attempt++) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Summary stopped");
                var result=datasets.result(context,job);
                if ("DONE".equals(result.state())) { finished=true; return result.result(); }
                if (!"RUNNING".equals(result.state()) && !"QUEUED".equals(result.state()) && !"PENDING".equals(result.state())) {
                    finished=true;
                    throw new ToolException(ToolError.Code.DEPENDENCY_UNAVAILABLE,"The node summary job did not complete",
                            ToolError.Retry.NEVER,ToolError.Outcome.COMPLETED);
                }
                Thread.sleep(500);
            }
            throw new ToolException(ToolError.Code.TIMEOUT,"The node summary job exceeded its polling budget",
                    ToolError.Retry.NEVER,ToolError.Outcome.IN_PROGRESS);
        } finally {
            if (!finished) {
                boolean interrupted=Thread.interrupted();
                try { datasets.cancel(context.withApproval("node_jobs.cancel",job,Duration.ofMinutes(2)),job); }
                catch (RuntimeException failure) { /* Job ownership remains recorded for reconciliation; never resubmit. */ }
                finally { if (interrupted) Thread.currentThread().interrupt(); }
            }
        }
    }
}
