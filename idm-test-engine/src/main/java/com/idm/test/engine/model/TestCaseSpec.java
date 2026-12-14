package com.idm.test.engine.model;

import java.util.List;
import java.util.Map;

/**
 * One named test case of a {@link ScenarioGroup}. A null {@code setup} means "use the group's";
 * an empty one means "no setup".
 */
public record TestCaseSpec(
        String name,
        String description,
        Map<String, FixtureSpec> fixtures,
        List<StepSpec> setup,
        List<StepSpec> steps,
        List<StepSpec> cleanup) {
}
