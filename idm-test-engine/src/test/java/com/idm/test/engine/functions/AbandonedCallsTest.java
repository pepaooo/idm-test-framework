package com.idm.test.engine.functions;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("AbandonedCalls")
class AbandonedCallsTest {

    /** Waits (at most 3s) until no abandoned call is alive, so no test leaves one behind for the next. */
    static void awaitNoAbandonedCall() throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
        while (AbandonedCalls.current().isPresent() && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertThat(AbandonedCalls.current()).as("an abandoned call outlived its test").isEmpty();
    }

    private final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    void cleanUp() throws InterruptedException {
        release.countDown();
        awaitNoAbandonedCall();
    }

    @Test
    @DisplayName("A free resource is closed at once")
    void freeResourceClosedAtOnce() {
        AtomicBoolean closed = new AtomicBoolean();

        AbandonedCalls.closeWhenFree(() -> closed.set(true));

        assertThat(closed).isTrue();
    }

    @Test
    @DisplayName("A resource is not closed under a live abandoned call, and is closed once it ends")
    void closedOnlyOnceTheAbandonedThreadEnds() throws InterruptedException {
        Thread holder = Thread.ofPlatform().daemon(true).start(() -> {
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        AbandonedCalls.abandon(holder, "nap", "run-7");
        AtomicBoolean closed = new AtomicBoolean();

        AbandonedCalls.closeWhenFree(() -> closed.set(true));

        assertThat(closed).isFalse();
        assertThat(AbandonedCalls.current()).hasValueSatisfying(abandoned -> {
            assertThat(abandoned.function()).isEqualTo("nap");
            assertThat(abandoned.runLabel()).isEqualTo("run-7");
            assertThat(abandoned.since()).isNotNull();
        });

        release.countDown();
        holder.join();
        awaitNoAbandonedCall();
        long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        while (!closed.get() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertThat(closed).isTrue();
    }
}
