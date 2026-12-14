package com.idm.test.engine.model;

import com.idm.test.engine.ValidationException;

import java.util.List;

/**
 * A scenario file read into its test cases. {@code problems} holds each distinct problem once: the
 * group's first, then one per invalid test case. A file that could not be loaded, or whose group
 * structure is broken, has no cases and exactly one problem. {@code group} is the group's name, or
 * null for a single-test or broken file.
 */
public record ScenarioFile(
        String sourceName,
        String group,
        List<TestCase> cases,
        List<ValidationException> problems) {

    public ScenarioFile {
        cases = List.copyOf(cases);
        problems = List.copyOf(problems);
    }
}
