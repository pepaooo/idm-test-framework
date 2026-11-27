package com.idm.test.scenarios.engine;

import com.idm.test.connector.ldap.client.LdapDirectories;
import com.idm.test.engine.ScenarioLoader;
import com.idm.test.engine.spi.StepType;
import com.idm.test.engine.steps.LdapCreateStep;
import com.idm.test.engine.steps.LdapDeleteStep;
import com.idm.test.engine.steps.LdapUpdateStep;
import com.idm.test.engine.steps.LdapVerifyStep;
import com.idm.test.wiring.EngineFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatCode;

/** The scenarios the guides ship load and validate, so a guide never hands out a broken one. */
@DisplayName("Scenarios shipped with the guides")
class ShippedExamplesTest {

    @Test
    @DisplayName("The Active Directory check validates (ITF-33)")
    void testAdSmokeValidates() throws Exception {
        LdapDirectories none = LdapDirectories.ofConnectors(Map.of(), null);
        Map<String, StepType> registry = new LinkedHashMap<>();
        for (StepType step : new StepType[]{new LdapCreateStep(none), new LdapVerifyStep(none),
                new LdapUpdateStep(none), new LdapDeleteStep(none)}) {
            registry.put(step.name(), step);
        }
        try (InputStream yaml = Files.newInputStream(Path.of("..", "docs", "guides", "examples", "ad-smoke.yaml"))) {
            var scenario = ScenarioLoader.load(yaml, "ad-smoke.yaml");
            assertThatCode(() -> EngineFactory.validator(registry).validate(scenario, "ad-smoke.yaml"))
                    .doesNotThrowAnyException();
        }
    }
}
