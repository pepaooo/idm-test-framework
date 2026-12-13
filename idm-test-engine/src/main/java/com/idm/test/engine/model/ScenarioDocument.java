package com.idm.test.engine.model;

/**
 * What a scenario file holds: one test ({@link Single}) or a group of named test cases
 * ({@link ScenarioGroup}).
 */
public sealed interface ScenarioDocument permits ScenarioDocument.Single, ScenarioGroup {

    /** A file with top-level {@code steps:}: one test, as before groups existed. */
    record Single(Scenario scenario) implements ScenarioDocument {
    }
}
