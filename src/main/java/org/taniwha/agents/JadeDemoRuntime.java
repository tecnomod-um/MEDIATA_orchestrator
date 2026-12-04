package org.taniwha.agents;

import com.fasterxml.jackson.databind.ObjectMapper;
import jade.core.Profile;
import jade.core.ProfileImpl;
import jade.wrapper.AgentContainer;
import jade.wrapper.AgentController;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.taniwha.agents.AgentContracts.*;
import org.taniwha.tools.*;
import org.taniwha.agents.platform.AgentToolBridge;
import org.taniwha.agents.platform.SpecialistRolePolicy;
import org.taniwha.agents.platform.SpecialistPlatform;
import org.taniwha.agents.platform.PlatformContracts.ApprovedPlan;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** Local, opt-in JADE platform. Approval remains a host responsibility, never an agent capability. */
@Component
@ConditionalOnProperty(name="mediata.agents.enabled",havingValue="true")
public class JadeDemoRuntime implements SmartLifecycle,AutoCloseable {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(JadeDemoRuntime.class);
    private static final int CAPACITY=8;
    private static final java.util.concurrent.atomic.AtomicReference<JadeDemoRuntime> OWNER=new java.util.concurrent.atomic.AtomicReference<>();
    private final ReadToolAdapter tools;
    private final ToolAccess access;
    private final ObjectMapper json;
    private final int port,timeoutSeconds;
    private final AgentToolBridge bridge;
    private final SpecialistRolePolicy roles;
    private SpecialistPlatform specialists;
    private org.taniwha.agents.mcp.McpAgentClient mcp;

    @org.springframework.beans.factory.annotation.Autowired(required=false)
    public void setMcpClient(org.taniwha.agents.mcp.McpAgentClient mcp) { this.mcp=mcp; }
    private final Semaphore slots=new Semaphore(CAPACITY);
    private final ConcurrentHashMap<String,InspectionSession<?>> sessions=new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String,AgentController> inspectors=new ConcurrentHashMap<>();
    private AgentContainer container;
    private String gatewayName;
    private ThreadPoolExecutor workers;
    private ScheduledThreadPoolExecutor timer;
    private java.nio.file.Path platformDirectory;
    private volatile boolean running;

    public JadeDemoRuntime(ReadToolAdapter tools,ToolAccess access,ObjectMapper json,
                           @Value("${mediata.agents.port:19099}") int port,
                           @Value("${mediata.agents.timeout-seconds:30}") int timeoutSeconds) {
        this(tools,access,json,port,timeoutSeconds,null,null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public JadeDemoRuntime(ReadToolAdapter tools,ToolAccess access,ObjectMapper json,
                           @Value("${mediata.agents.port:19099}") int port,
                           @Value("${mediata.agents.timeout-seconds:30}") int timeoutSeconds,
                           AgentToolBridge bridge,SpecialistRolePolicy roles) {
        if(port<0 || port>65535 || timeoutSeconds<1 || timeoutSeconds>120) throw new IllegalArgumentException("Invalid local JADE configuration");
        this.tools=tools; this.access=access; this.json=json; this.port=port; this.timeoutSeconds=timeoutSeconds;
        this.bridge=bridge; this.roles=roles;
    }

    @Override public synchronized void start() {
        if(running) return;
        if(!OWNER.compareAndSet(null,this)) throw new IllegalStateException("Only one embedded JADE platform may run in this JVM");
        workers=new ThreadPoolExecutor(2,2,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(CAPACITY),r->{
            var thread=new Thread(r,"mediata-agent-tool"); thread.setDaemon(true); return thread;
        },new ThreadPoolExecutor.AbortPolicy());
        timer=new ScheduledThreadPoolExecutor(1,r->{ var thread=new Thread(r,"mediata-agent-timeout"); thread.setDaemon(true); return thread; });
        timer.setRemoveOnCancelPolicy(true);
        try {
            var profile=new ProfileImpl(true);
            platformDirectory=java.nio.file.Files.createTempDirectory("mediata-jade-");
            profile.setParameter(Profile.FILE_DIR,platformDirectory.toString());
            // JADE retains its dispatcher identity across embedded container restarts in one JVM.
            profile.setParameter(Profile.PLATFORM_ID,"mediata-local");
            profile.setParameter(Profile.LOCAL_HOST,"127.0.0.1"); profile.setParameter(Profile.MAIN_HOST,"127.0.0.1");
            profile.setParameter(Profile.MAIN_PORT,Integer.toString(port)); profile.setParameter(Profile.LOCAL_PORT,Integer.toString(port));
            profile.setParameter(Profile.IMTP,"jade.imtp.leap.LEAPIMTPManager");
            profile.setParameter(Profile.NO_MTP,"true"); profile.setParameter(Profile.GUI,"false");
            profile.setParameter(Profile.NO_DISPLAY,"true"); profile.setParameter(Profile.DETECT_MAIN,"false");
            profile.setParameter(jade.imtp.leap.JICP.JICPServer.ACCEPT_LOCAL_HOST_ONLY,"true");
            profile.setParameter(jade.imtp.leap.JICP.JICPServer.ACCEPT_MEDIATORS,"false");
            profile.setParameter(Profile.ACCEPT_FOREIGN_AGENTS,"false"); profile.setParameter(Profile.SERVICES,"");
            var runtime=jade.core.Runtime.instance(); runtime.setCloseVM(false);
            container=runtime.createMainContainer(profile);
            if(container==null) throw new IllegalStateException("JADE container could not start");
            gatewayName="tools-"+UUID.randomUUID();
            var ready=new CompletableFuture<Void>();
            var gateway=container.acceptNewAgent(gatewayName,new ToolGatewayAgent(tools,json,sessions,workers,ready));
            gateway.start(); ready.get(10,TimeUnit.SECONDS);
            if(bridge!=null) {
                specialists=new SpecialistPlatform(container,bridge,roles,json,workers,mcp);
                specialists.start();
            }
            running=true;
        } catch(Exception failure) {
            stop(); throw new IllegalStateException("The local JADE platform could not start",failure);
        }
    }

    public synchronized CompletableFuture<InspectionReport> inspect(Authentication caller,InspectionRequest request) {
        access.requireUser(caller);
        if(request==null) throw new IllegalArgumentException("Inspection request is required");
        if(!running) throw unavailable();
        if(!slots.tryAcquire()) throw new ToolException(ToolError.Code.CAPACITY_EXCEEDED,"The demo agent is busy",
                ToolError.Retry.SAFE_TO_RETRY,ToolError.Outcome.NOT_STARTED);
        var session=new InspectionSession<InspectionReport>(request,ToolCallContext.readOnly(caller),Instant.now().plusSeconds(timeoutSeconds));
        return launch(session,new DiscoveryDemoAgent(session,gatewayName,json));
    }

    public synchronized CompletableFuture<DatasetSummaryContracts.Report> summarize(ToolCallContext context,
            DatasetSummaryContracts.Request request, DatasetSummaryPolicy policy) {
        access.requireUser(context.authentication());
        if(request==null || policy==null) throw new IllegalArgumentException("Summary request and policy required");
        if(!running) throw unavailable();
        if(!slots.tryAcquire()) throw new ToolException(ToolError.Code.CAPACITY_EXCEEDED,"Agents are busy",
                ToolError.Retry.SAFE_TO_RETRY,ToolError.Outcome.NOT_STARTED);
        var session=new InspectionSession<DatasetSummaryContracts.Report>(request,policy,context,Instant.now().plusSeconds(timeoutSeconds));
        return launch(session,new DatasetSummaryAgent(session,gatewayName,json,policy));
    }

    public synchronized CompletableFuture<SpecialistPlatform.PlanReport> executePlan(ApprovedPlan plan) {
        if(plan==null || plan.contexts().isEmpty()) throw new IllegalArgumentException("An approved host plan is required");
        access.requireUser(plan.contexts().get(0).authentication());
        if(!running || specialists==null) throw unavailable();
        if(!slots.tryAcquire()) throw new ToolException(ToolError.Code.CAPACITY_EXCEEDED,"Agents are busy",
                ToolError.Retry.SAFE_TO_RETRY,ToolError.Outcome.NOT_STARTED);
        CompletableFuture<SpecialistPlatform.PlanReport> future;
        try { future=specialists.execute(plan); }
        catch(RuntimeException failure) { slots.release(); throw failure; }
        long remaining=Math.min(TimeUnit.SECONDS.toMillis(timeoutSeconds),
                java.time.Duration.between(Instant.now(),plan.deadline()).toMillis());
        var timeout=timer.schedule(()->future.completeExceptionally(new ToolException(ToolError.Code.TIMEOUT,
                "Plan execution timed out; reconcile completed or in-flight operations before retrying",
                ToolError.Retry.RECONCILE_FIRST,ToolError.Outcome.UNKNOWN)),Math.max(1,remaining),TimeUnit.MILLISECONDS);
        future.whenComplete((report,failure)->{ timeout.cancel(false); slots.release(); });
        return future;
    }

    private <R> CompletableFuture<R> launch(InspectionSession<R> session,jade.core.Agent implementation) {
        sessions.put(session.id,session);
        session.result.whenComplete((result,failure)->{
            sessions.remove(session.id,session); inspectors.remove(session.id); slots.release(); session.cancelWork();
            if(session.timeout!=null) session.timeout.cancel(false);
            workers.purge();
        });
        try {
            var agent=container.acceptNewAgent(session.agentName,implementation);
            inspectors.put(session.id,agent);
            session.timeout=timer.schedule(()->{
                if(!session.result.isDone()) { session.fail(ToolError.Code.TIMEOUT,"The read-only agent inspection timed out"); kill(agent); }
            },timeoutSeconds,TimeUnit.SECONDS);
            session.result.whenComplete((report,failure)->{ if(session.result.isCancelled()) kill(agent); });
            agent.start();
        } catch(Exception failed) {
            AgentController orphan=inspectors.get(session.id); if(orphan!=null) kill(orphan);
            session.result.completeExceptionally(unavailable());
        }
        return session.result;
    }

    @Override public synchronized void stop() {
        if(container==null && OWNER.get()!=this) return;
        running=false;
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);
        var active=new ArrayList<>(inspectors.values());
        sessions.values().forEach(session->session.fail(ToolError.Code.DEPENDENCY_UNAVAILABLE,"The local agent platform stopped"));
        if(specialists!=null) { specialists.close(); specialists=null; }
        active.forEach(JadeDemoRuntime::kill);
        if(workers!=null) workers.shutdownNow();
        if(timer!=null) timer.shutdownNow();
        if(container!=null) {
            // Stopping just the container leaves JADE's AMS/DF system agents alive.
            try { container.getPlatformController().kill(); }
            catch(Exception failure) { try { container.kill(); } catch(Exception ignored) { log.warn("The local JADE platform could not be stopped normally"); } }
            container=null;
        }
        boolean clean=awaitCleanup(deadline);
        if(platformDirectory!=null) {
            try(var paths=java.nio.file.Files.walk(platformDirectory)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path->{ try { java.nio.file.Files.deleteIfExists(path); } catch(java.io.IOException ignored) { } });
            } catch(java.io.IOException ignored) { }
            platformDirectory=null;
        }
        if(clean) OWNER.compareAndSet(this,null);
        else log.warn("JADE shutdown did not finish within the deadline; restart the JVM before starting another agent platform");
    }

    private boolean awaitCleanup(long deadline) {
        try {
            long quietSince=0;
            while(System.nanoTime()<deadline) {
                // LEAP cleanup outlives kill(). Observe quiescence rather than relying on a version-dependent callback.
                boolean jadeThreads=Thread.getAllStackTraces().entrySet().stream()
                        .anyMatch(entry->entry.getKey()!=Thread.currentThread() && entry.getKey().isAlive()
                                && Arrays.stream(entry.getValue()).anyMatch(frame->frame.getClassName().startsWith("jade.")));
                if(!jadeThreads && (workers==null || workers.isTerminated()) && (timer==null || timer.isTerminated())) {
                    if(quietSince==0) quietSince=System.nanoTime();
                    if(System.nanoTime()-quietSince>=TimeUnit.MILLISECONDS.toNanos(500)) return true;
                } else quietSince=0;
                Thread.sleep(50);
            }
        } catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        return false;
    }
    @Override public void close() { stop(); }
    @Override public boolean isRunning() { return running; }
    private static void kill(AgentController agent) { try { agent.kill(); } catch(Exception ignored) { } }
    private static ToolException unavailable() { return new ToolException(ToolError.Code.DEPENDENCY_UNAVAILABLE,
            "The local agent platform is unavailable",ToolError.Retry.SAFE_TO_RETRY,ToolError.Outcome.NOT_STARTED); }
}
