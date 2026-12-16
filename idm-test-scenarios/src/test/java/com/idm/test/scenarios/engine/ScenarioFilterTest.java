package com.idm.test.scenarios.engine;

import com.idm.test.engine.ScenarioValidator;
import com.idm.test.engine.result.RunInfo;
import com.idm.test.wiring.EngineFactory;
import com.idm.test.wiring.StepRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@code -Dscenario} narrows a run to the files and test cases an author is working on. A filter
 * that selects nothing must fail, never pass having run zero tests, so most of these tests
 * are about the refusals.
 * <p>
 * Tests {@link ScenarioSupport#select} and {@link ScenarioSupport#buildTests} directly with the pattern
 * as an argument, so nothing here sets a system property that could leak into other tests. Nothing runs
 * a step, so the validator needs the step names but none of their connectors.
 */
@DisplayName("Scenario filter (-Dscenario)")
class ScenarioFilterTest {

    private static final String DIR = "scenarios";
    private static final String GROUP = "group-user-lifecycle-in-ldap.yaml";

    private final ScenarioValidator validator = EngineFactory.validator(StepRegistry.of(
            null, null, null, null, null, null, null, null, null, null, null), TestFunctions.library());

    @Test
    @DisplayName("A filter that matches nothing fails, listing what is available")
    void testNoMatchFails() {
        assertThatThrownBy(() -> ScenarioSupport.select(DIR, "provisoning-user-to-ldap.yaml", validator))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("-Dscenario=provisoning-user-to-ldap.yaml")
                .hasMessageContaining(DIR)
                .hasMessageContaining("provisioning-user-to-ldap.yaml")
                .hasMessageContaining("roles-assign-multiple.yaml");
    }

    @Test
    @DisplayName("A filter against an empty directory fails and says there is nothing to choose from")
    void testNoMatchInEmptyDirectoryFails() {
        assertThatThrownBy(() -> ScenarioSupport.select("no-such-directory", "anything.yaml", validator))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("-Dscenario=anything.yaml")
                .hasMessageContaining("Available: none");
    }

    @Test
    @DisplayName("A blank filter fails rather than guessing")
    void testBlankFilterFails() {
        assertThatThrownBy(() -> ScenarioSupport.select(DIR, "  ", validator))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("is set but empty");
    }

    @Test
    @DisplayName("A glob selects files by name, so 'provisioning-*' does not take 'deprovisioning-*'")
    void testGlobSelectsFiles() {
        assertThat(ScenarioSupport.select(DIR, "provisioning-*", validator).files())
                .extracting(file -> file.sourceName())
                .contains("provisioning-user-to-ldap.yaml")
                .doesNotContain("deprovisioning-user-delete.yaml");
    }

    @Test
    @DisplayName("file#case selects the matching test cases: one container holding one test")
    void testCasePatternSelectsCases() {
        List<DynamicNode> nodes = ScenarioSupport.buildTests(
                ScenarioSupport.select(DIR, GROUP + "#modify*", validator), null,
                Path.of("target", "unused-results.json"), scenarios -> RunInfo.minimal("Embedded"));

        assertThat(nodes).hasSize(1);
        DynamicContainer container = (DynamicContainer) nodes.get(0);
        assertThat(container.getDisplayName()).isEqualTo(GROUP);
        assertThat(container.getChildren().map(DynamicNode::getDisplayName))
                .containsExactly("modify - department");
    }

    @Test
    @DisplayName("A group file without a case pattern runs every case, in file order")
    void testGroupFileHoldsAllCases() {
        List<DynamicNode> nodes = ScenarioSupport.buildTests(
                ScenarioSupport.select(DIR, GROUP, validator), null,
                Path.of("target", "unused-results.json"), scenarios -> RunInfo.minimal("Embedded"));

        assertThat(((DynamicContainer) nodes.get(0)).getChildren().map(DynamicNode::getDisplayName))
                .containsExactly("create - attributes", "modify - department", "override - no setup",
                        "fixture override");
    }

    @Test
    @DisplayName("A single-test file stays one dynamic test")
    void testSingleFileStaysOneTest() {
        List<DynamicNode> nodes = ScenarioSupport.buildTests(
                ScenarioSupport.select(DIR, "provisioning-user-to-ldap.yaml", validator), null,
                Path.of("target", "unused-results.json"), scenarios -> RunInfo.minimal("Embedded"));

        assertThat(nodes).singleElement().isInstanceOf(DynamicTest.class)
                .extracting(DynamicNode::getDisplayName).isEqualTo("provisioning-user-to-ldap.yaml");
    }

    @Test
    @DisplayName("A case pattern that matches no case fails, naming the pattern")
    void testUnknownCaseFails() {
        assertThatThrownBy(() -> ScenarioSupport.select(DIR, GROUP + "#nope", validator))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("-Dscenario=" + GROUP + "#nope")
                .hasMessageContaining(DIR);
    }
}
