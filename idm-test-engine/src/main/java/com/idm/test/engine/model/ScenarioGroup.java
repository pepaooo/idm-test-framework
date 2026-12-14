package com.idm.test.engine.model;

import java.util.List;
import java.util.Map;

/**
 * A file with top-level {@code tests:}: shared fixtures, setup and cleanup, and named test cases.
 * {@code setup} and {@code cleanup} are never null.
 */
public record ScenarioGroup(
        String name,
        String description,
        Map<String, FixtureSpec> fixtures,
        List<StepSpec> setup,
        List<StepSpec> cleanup,
        List<TestCaseSpec> tests) implements ScenarioDocument {

    public ScenarioGroup {
        setup = setup == null ? List.of() : setup;
        cleanup = cleanup == null ? List.of() : cleanup;
    }
}
