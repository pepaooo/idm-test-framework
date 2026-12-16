package com.idm.test.engine.functions;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The trusted calls this process left running at their timeout, tracked per process rather than per run,
 * because {@code idmtest ui} lives across many runs.
 * <p>
 * While one is alive, {@link TrustedEvaluator} refuses every new call at once, so at most one exists at a
 * time. Resources a running call may use, such as a run's JAR class loader, are handed to
 * {@link #closeWhenFree}: they are closed only once no abandoned call is alive, never under a running thread.
 */
public final class AbandonedCalls {

    private static final Logger LOG = LoggerFactory.getLogger(AbandonedCalls.class);

    /**
     * @param function the function (or expression) that was left running
     * @param runLabel the run it belonged to
     * @param since    when it was abandoned
     */
    public record Abandoned(String function, String runLabel, Instant since) {
    }

    private record Entry(Thread thread, Abandoned abandoned) {
    }

    private static final Object LOCK = new Object();
    private static final List<Entry> ENTRIES = new ArrayList<>();
    private static final List<AutoCloseable> PENDING = new ArrayList<>();

    private AbandonedCalls() {
    }

    /** The abandoned call that is still alive, if any. */
    public static Optional<Abandoned> current() {
        List<AutoCloseable> toClose;
        Optional<Abandoned> alive;
        synchronized (LOCK) {
            ENTRIES.removeIf(entry -> !entry.thread().isAlive());
            alive = ENTRIES.stream().map(Entry::abandoned).findFirst();
            toClose = takePendingIfFree();
        }
        closeAll(toClose);
        return alive;
    }

    /**
     * Closes {@code resource} now when no abandoned call is alive; otherwise once every abandoned call's
     * thread has ended. A resource is never closed under a running call.
     */
    public static void closeWhenFree(AutoCloseable resource) {
        synchronized (LOCK) {
            ENTRIES.removeIf(entry -> !entry.thread().isAlive());
            if (!ENTRIES.isEmpty()) {
                PENDING.add(resource);
                return;
            }
        }
        closeAll(List.of(resource));
    }

    /** Records {@code thread} as a call left running at its timeout, until it ends. */
    static void abandon(Thread thread, String function, String runLabel) {
        Entry entry = new Entry(thread, new Abandoned(function, runLabel, Instant.now()));
        synchronized (LOCK) {
            ENTRIES.add(entry);
        }
        Thread.ofVirtual().name("idmtest-function-watch").start(() -> {
            boolean interrupted = false;
            while (thread.isAlive()) {
                try {
                    thread.join();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            current();
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /** Called under the lock: the pending resources, taken, once no abandoned call is alive. */
    private static List<AutoCloseable> takePendingIfFree() {
        if (!ENTRIES.isEmpty() || PENDING.isEmpty()) {
            return List.of();
        }
        List<AutoCloseable> taken = List.copyOf(PENDING);
        PENDING.clear();
        return taken;
    }

    private static void closeAll(List<AutoCloseable> resources) {
        for (AutoCloseable resource : resources) {
            try {
                resource.close();
            } catch (Exception e) {
                LOG.warn("Could not close {} after a function call: {}", resource, e.toString());
            }
        }
    }
}
