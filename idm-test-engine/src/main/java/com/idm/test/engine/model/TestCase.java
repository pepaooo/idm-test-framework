package com.idm.test.engine.model;

import com.idm.test.engine.ValidationException;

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

    public boolean valid() {
        return problem == null;
    }
}
