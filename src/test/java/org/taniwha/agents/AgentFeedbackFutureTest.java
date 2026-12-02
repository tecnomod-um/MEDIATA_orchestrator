package org.taniwha.agents;

import org.junit.jupiter.api.Test;
import org.taniwha.agents.platform.PlatformContracts.ProgressStage;
import java.util.concurrent.CompletableFuture;
import static org.assertj.core.api.Assertions.*;

class AgentFeedbackFutureTest {
    @Test void cancellationCannotBeOverwrittenByLateWorkerActivity() {
        var future=new AgentFeedbackFuture<String>(1);
        future.event(ProgressStage.STARTED,"datasets.profile","Working");
        var before=future.progress();
        assertThat(future.cancel(true)).isTrue();
        var stopped=future.progress();
        future.event(ProgressStage.COMPLETED,"datasets.profile","Late result");
        assertThat(future.complete("late")).isFalse();
        assertThat(future.completeExceptionally(new IllegalStateException())).isFalse();
        assertThat(future.progress()).isEqualTo(stopped);
        assertThat(before.events()).hasSize(2);
        assertThat(stopped.events()).last().satisfies(event->assertThat(event.stage()).isEqualTo(ProgressStage.CANCELLED));
    }

    @Test void activityIsBoundedImmutableAndOnlyAttachedToItsOwnFuture() {
        var future=new AgentFeedbackFuture<String>(100);
        for(int i=0;i<100;i++) future.event(ProgressStage.STARTED,"discovery.nodes","Working");
        assertThat(future.progress().events()).hasSize(64);
        assertThatThrownBy(()->future.progress().events().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThat(AgentFeedbackFuture.progress(new CompletableFuture<>())).isNull();
        future.complete("done");
        assertThat(future.progress().events()).last().satisfies(event->assertThat(event.sequence()).isEqualTo(102));
    }
}
