package org.taniwha.agents;

import jade.lang.acl.ACLMessage;
import org.taniwha.agents.AgentContracts.*;
import org.taniwha.tools.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** Host-owned identity and conversation state. None of this object is serialized into ACL content. */
final class InspectionSession<R> {
    final String id = UUID.randomUUID().toString();
    final String agentName = "inspect-" + UUID.randomUUID();
    final String proof = UUID.randomUUID().toString() + UUID.randomUUID();
    final InspectionRequest request;
    final ToolCallContext context;
    final Instant deadline;
    final AgentFeedbackFuture<R> result;
    final DatasetSummaryContracts.Request summary;
    private final DatasetSummaryPolicy summaryPolicy;
    private com.fasterxml.jackson.databind.JsonNode baseline;
    private boolean profiled, filtered;
    private final Set<String> seen = new HashSet<>();
    private final Set<String> discoveredNodes = new HashSet<>();
    private final List<MessageTrace> trace = new ArrayList<>();
    volatile Future<?> work;
    volatile ScheduledFuture<?> timeout;

    InspectionSession(InspectionRequest request, ToolCallContext context, Instant deadline) {
        this.request=request; this.context=context; this.deadline=deadline;
        this.summary=null; this.summaryPolicy=null;
        this.result=new AgentFeedbackFuture<>(3+2*request.maxNodes());
    }

    InspectionSession(DatasetSummaryContracts.Request summary, DatasetSummaryPolicy policy,
                      ToolCallContext context, Instant deadline) {
        this.request=new InspectionRequest(summary.projectId(),1); this.context=context; this.deadline=deadline;
        this.summary=summary; this.summaryPolicy=policy;
        this.result=new AgentFeedbackFuture<>(summary.filters().isEmpty()?1:2);
    }

    boolean active() { return !result.isDone() && Instant.now().isBefore(deadline); }

    boolean accepts(ACLMessage message) {
        String supplied=message.getUserDefinedParameter(AgentProtocol.PROOF);
        return active() && id.equals(message.getConversationId()) && message.getSender()!=null
                && agentName.equals(message.getSender().getLocalName()) && supplied!=null && supplied.length()==proof.length()
                && MessageDigest.isEqual(proof.getBytes(StandardCharsets.UTF_8),supplied.getBytes(StandardCharsets.UTF_8));
    }

    synchronized boolean claim(String replyWith,Command command) {
        if (!active() || replyWith==null || replyWith.length()>100 || seen.size()>=(summary==null?3+2*request.maxNodes():2) || !seen.add(replyWith)) return false;
        if (summary!=null) {
            if (command instanceof SummaryProfile profile && !profiled && profile.request().equals(summaryPolicy.profileRequest(summary))) {
                profiled=true; return true;
            }
            if (command instanceof SummaryFilter filter && profiled && !filtered && baseline!=null && !summary.filters().isEmpty()
                    && filter.request().equals(summaryPolicy.filterRequest(summary,baseline))) {
                filtered=true; return true;
            }
            return false;
        }
        if (command instanceof ListNodes nodes) return Objects.equals(request.projectId(),nodes.query().projectId());
        if (command instanceof Metadata metadata) return permitted(metadata.node().nodeId(),metadata.node().projectId());
        if (command instanceof Fdp fdp) return fdp.query().resource()==org.taniwha.tools.dto.NodeToolContracts.FdpResource.ROOT
                && permitted(fdp.query().node().nodeId(),fdp.query().node().projectId());
        return command instanceof Capabilities || command instanceof Projects;
    }

    synchronized void baseline(com.fasterxml.jackson.databind.JsonNode data) {
        if (summary!=null) { summaryPolicy.validate(summary,data); baseline=data.deepCopy(); }
    }

    synchronized ToolCallContext executionContext(Command command) {
        // The submitted task authorizes only the exact, host-validated aggregate computations.
        if (summary!=null && command instanceof SummaryProfile profile && profiled
                && profile.request().equals(summaryPolicy.profileRequest(summary)))
            return context.withApproval(command.toolName(),profile.request(),java.time.Duration.ofSeconds(120));
        if (summary!=null && command instanceof SummaryFilter filter && filtered && baseline!=null
                && filter.request().equals(summaryPolicy.filterRequest(summary,baseline)))
            return context.withApproval(command.toolName(),filter.request(),java.time.Duration.ofSeconds(120));
        if (summary!=null) throw new org.springframework.security.access.AccessDeniedException("Command was not admitted by this summary task");
        return context;
    }

    private boolean permitted(String node,String project) {
        return discoveredNodes.contains(node) && Objects.equals(request.projectId(),project);
    }

    synchronized void discovered(com.fasterxml.jackson.databind.JsonNode nodes) {
        discoveredNodes.clear();
        if (nodes.isArray()) for (int i=0;i<Math.min(nodes.size(),request.maxNodes());i++) discoveredNodes.add(nodes.get(i).path("nodeId").asText());
        result.total(3+2*discoveredNodes.size());
    }

    synchronized void trace(ACLMessage message,String operation) {
        switch(message.getPerformative()) {
            case ACLMessage.REQUEST -> result.event(org.taniwha.agents.platform.PlatformContracts.ProgressStage.ASSIGNED,operation,"Discovery agent requested the next operation.");
            case ACLMessage.INFORM -> result.event(org.taniwha.agents.platform.PlatformContracts.ProgressStage.COMPLETED,operation,"Operation returned a result.");
            case ACLMessage.FAILURE, ACLMessage.REFUSE -> result.event(org.taniwha.agents.platform.PlatformContracts.ProgressStage.FAILED,operation,"Operation could not be completed.");
            default -> { }
        }
        if (trace.size()<40) trace.add(new MessageTrace(message.getSender()==null?agentName:message.getSender().getLocalName(),
                message.getAllReceiver().hasNext()?((jade.core.AID)message.getAllReceiver().next()).getLocalName():agentName,
                ACLMessage.getPerformative(message.getPerformative()),message.getConversationId(),message.getReplyWith(),
                message.getInReplyTo(),operation,Instant.now()));
    }
    synchronized List<MessageTrace> messages() { return List.copyOf(trace); }
    void fail(ToolError.Code code,String message) {
        result.completeExceptionally(new ToolException(code,message,ToolError.Retry.NEVER,ToolError.Outcome.NOT_STARTED));
    }
    void cancelWork() { Future<?> current=work; if(current!=null) current.cancel(true); }
}
