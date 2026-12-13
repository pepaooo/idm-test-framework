package com.idm.test.engine.model;

import com.idm.test.engine.ValidationException;
import com.idm.test.engine.result.ScenarioResult;
import com.idm.test.engine.result.StepResult;

import java.util.List;

/**
 * One test of a scenario file: the whole file for a single-test file, or one expanded test case of a
 * group. Exactly one of {@code scenario} and {@code problem} is non-null. {@code group} and
 * {@code name} are null for a single-test file.
 *
 * @param setupSize       how many of the scenario's first steps came from the (group or own) setup
 * @param caseCleanupSize how many of the scenario's first cleanup entries are the case's own; the
 *                        rest are the group's
 */
public record TestCase(
        String sourceName,
        String group,
        String name,
        Scenario scenario,
        ValidationException problem,
        int setupSize,
        int caseCleanupSize) {

    public TestCase {
        if ((scenario == null) == (problem == null)) {
            throw new IllegalArgumentException("a test case has either a scenario or a problem");
        }
    }

    /** The test key: the file name, or {@code file#case} for a test case of a group. */
    public String key() {
        return name == null ? sourceName : sourceName + "#" + name;
    }

    /** For people: the file name, or {@code file › case}. */
    public String label() {
        return name == null ? sourceName : sourceName + " › " + name;
    }

    /**
     * {@code result} as this test case's: for a case of a group, its group and case name, and each step
     * in the section it came from ({@code setup} while the index is below {@link #setupSize}, else
     * {@code steps}). A single-test file's result is returned unchanged.
     */
    public ScenarioResult label(ScenarioResult result) {
        if (name == null) {
            return result;
        }
        List<StepResult> steps = result.steps() == null ? null
                : result.steps().stream().map(this::label).toList();
        return result.withSteps(steps).withTestCase(group, name);
    }

    /** {@code step}, as a live event, in the section it came from; unchanged for a single-test file. */
    public StepResult label(StepResult step) {
        return name == null ? step : step.withSection(step.index() < setupSize ? "setup" : "steps");
    }

    public boolean valid() {
        return problem == null;
    }
}
