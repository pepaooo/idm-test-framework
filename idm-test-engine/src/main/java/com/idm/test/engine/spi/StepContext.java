package com.idm.test.engine.spi;

import java.time.Instant;
import java.util.Objects;

/**
 * What the engine knows about the scenario a step runs in, for the few steps that need more than
 * their parameters. Step instances are shared between scenarios (and between threads of a run), so
 * anything scenario-specific has to arrive here rather than live in the step.
 *
 * @param scenarioStartedAt when the scenario began: the same for every step, every attempt of a wait
 *                          and every cleanup entry of one scenario. {@code file.verify} uses it so that a
 *                          file left by an earlier run cannot make it pass.
 * @param memory            what this step occurrence remembers across its wait attempts
 *                          ({@link StepMemory}); fresh for each step and cleanup entry
 */
public record StepContext(Instant scenarioStartedAt, StepMemory memory) {

    public StepContext {
        Objects.requireNonNull(scenarioStartedAt, "scenarioStartedAt");
        Objects.requireNonNull(memory, "memory");
    }

    /** A context with a fresh memory. */
    public StepContext(Instant scenarioStartedAt) {
        this(scenarioStartedAt, new StepMemory());
    }

    /** The context for one step occurrence: the same scenario start, a fresh memory for its attempts. */
    public StepContext forStep() {
        return new StepContext(scenarioStartedAt, new StepMemory());
    }
}
