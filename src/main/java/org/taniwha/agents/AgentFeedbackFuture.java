package org.taniwha.agents;

import org.taniwha.agents.platform.PlatformContracts.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;

/** Host-only activity survives session cleanup without retaining tool inputs or credentials. */
final class AgentFeedbackFuture<R> extends CompletableFuture<R> {
    private final ArrayList<ProgressEvent> events = new ArrayList<>();
    private int total, completed, step = -1;
    private long sequence;
    private boolean terminal;

    AgentFeedbackFuture(int total) {
        this.total = total;
        event(ProgressStage.PLANNED, null, "Discovery task is ready.");
    }

    synchronized void event(ProgressStage stage, String tool, String message) {
        if (terminal) return;
        if (stage == ProgressStage.ASSIGNED) step++;
        if (stage == ProgressStage.COMPLETED) completed++;
        append(stage, tool, message);
    }

    synchronized void total(int total) { if (!terminal) this.total = total; }

    private void append(ProgressStage stage, String tool, String message) {
        if (events.size() == 64) events.remove(0);
        events.add(new ProgressEvent(++sequence, Instant.now(), ProgressActor.DISCOVERY, stage, step, tool, message));
    }

    synchronized PlanProgress progress() {
        return new PlanProgress(events.get(events.size() - 1).at(), total, completed, events);
    }

    static PlanProgress progress(CompletableFuture<?> future) {
        return future instanceof AgentFeedbackFuture<?> tracked ? tracked.progress() : null;
    }

    private synchronized boolean finish(ProgressStage stage, String message) {
        if (terminal) return false;
        terminal = true;
        append(stage, null, message);
        return true;
    }

    // Complete outside the activity lock: callbacks may acquire service execution locks.
    @Override public boolean complete(R value) {
        return finish(ProgressStage.COMPLETED, "Discovery task finished. Review the report for any omitted or failed checks.") && super.complete(value);
    }
    @Override public boolean completeExceptionally(Throwable failure) {
        return finish(ProgressStage.FAILED, "Discovery task failed. Review the task error.") && super.completeExceptionally(failure);
    }
    @Override public boolean cancel(boolean interrupt) {
        return finish(ProgressStage.CANCELLED, "Stopped observing this task; submitted node processing may continue.") && super.cancel(interrupt);
    }
}
