package com.idm.test.scenarios.engine;

import com.idm.test.engine.ScenarioEngine;
import com.idm.test.engine.ScenarioValidator;
import com.idm.test.engine.expr.EncryptionKeys;
import com.idm.test.engine.result.SecretValues;
import com.idm.test.engine.spi.StepType;
import com.idm.test.scenarios.base.BaseIntegrationTest;
import com.idm.test.wiring.EngineFactory;
import com.idm.test.wiring.StepRegistry;
import com.idm.test.wiring.RunInfos;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;

import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Runs every YAML scenario under src/test/resources/scenarios as its own test (a group file as a
 * container with one test per test case), or, when {@code -Dscenario=<glob>[#<case-glob>]} is set, only the
 * files and test cases it selects (see {@link ScenarioSupport#select}).
 * <p>
 * This is the adapter between the engine and JUnit. It is the only place that knows about
 * both: the engine takes its connectors by constructor, and Spring supplies them here.
 */
@DisplayName("YAML scenarios")
class YamlScenarioTest extends BaseIntegrationTest {

    private static final String SCENARIO_DIR = "scenarios";
    private static final Path RESULTS = Path.of("target", "scenario-results.json");

    @Autowired
    private Environment environment;

    @TestFactory
    @DisplayName("Each scenario file runs as its own test")
    Stream<DynamicNode> scenarios() throws Exception {
        Map<String, StepType> registry = StepRegistry.of(
                ldapDirectories, databaseConnector, roleServiceConnector,
                resourceServiceConnector, idmRestConnector, restProperties, restAuthenticator, fileConnector,
                commandConnector, commandApproval, TestFunctions.environment());
        ScenarioValidator validator = EngineFactory.validator(registry, TestFunctions.library());
        ScenarioEngine engine = EngineFactory.engine(registry, testDataGenerator, testExecutor, executorProperties,
                new SecretValues(), Map.of(), EncryptionKeys.empty(), TestFunctions.environment());

        return ScenarioSupport.buildTests(ScenarioSupport.selectedScenarios(SCENARIO_DIR, validator), engine, RESULTS,
                scenarios -> RunInfos.of("runner.name.embedded", environment, scenarios)).stream();
    }
}
