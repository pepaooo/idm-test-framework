package com.idm.test.engine;

import com.idm.test.engine.functions.FunctionLibrary;
import com.idm.test.engine.functions.FunctionSource;
import com.idm.test.engine.model.FixtureSpec;
import com.idm.test.engine.model.Scenario;
import com.idm.test.engine.model.StepSpec;
import com.idm.test.engine.spi.StepOutcome;
import com.idm.test.engine.spi.StepType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("ScenarioValidator with a function library")
class ScenarioValidatorFunctionsTest {

    private static final StepType ACTION = new StepType() {
        public String name() { return "ldap.create"; }
        public Set<String> requiredParams() { return Set.of("dn"); }
        public Set<String> acceptedParams() { return Set.of("dn", "attributes"); }
        public StepOutcome execute(Map<String, Object> params, boolean captureRequested) { return StepOutcome.success("ok"); }
    };

    private final ScenarioValidator validator = new ScenarioValidator(
            Map.of("ldap.create", ACTION), Set.of("random-user"),
            FunctionLibrary.load(List.of(new FunctionSource("ids.js",
                    "function samAccountName(a, b) { return a + b; }".getBytes(StandardCharsets.UTF_8)))));

    private static Scenario scenario(Map<String, FixtureSpec> fixtures, List<StepSpec> steps) {
        return new Scenario("s", null, fixtures, steps, List.of());
    }

    private static StepSpec step(Map<String, Object> params) {
        return new StepSpec("ldap.create", new LinkedHashMap<>(params));
    }

    private static FixtureSpec generated() {
        return new FixtureSpec("random-user", null, null);
    }

    private static String keyOf(Throwable thrown) {
        return ((ValidationException) thrown).where().orElseThrow().problem().key();
    }

    @Test
    void asNameEqualToLibraryFunctionIsRefused() {
        Scenario scenario = scenario(Map.of(), List.of(step(Map.of("dn", "cn=a", "as", "samAccountName"))));

        assertThatThrownBy(() -> validator.validate(scenario, "s.yaml"))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(keyOf(e)).isEqualTo("validation.binding.functionName"));
    }

    @Test
    void fixtureNameEqualToLibraryFunctionIsRefused() {
        Scenario scenario = scenario(Map.of("samAccountName", generated()), List.of(step(Map.of("dn", "cn=a"))));

        assertThatThrownBy(() -> validator.validate(scenario, "s.yaml"))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(keyOf(e)).isEqualTo("validation.binding.functionName"));
    }

    @Test
    void groupFixtureNameEqualToLibraryFunctionIsRefused() {
        assertThatThrownBy(() -> validator.validateFixtures(Map.of("samAccountName", generated()), "g.yaml"))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(keyOf(e)).isEqualTo("validation.binding.functionName"));
    }

    @Test
    void libraryFunctionIsKnownInExpression() {
        Scenario scenario = scenario(Map.of("user", generated()), List.of(step(Map.of(
                "dn", "js:{ samAccountName(user.firstName, user.lastName) }"))));

        assertThatCode(() -> validator.validate(scenario, "s.yaml")).doesNotThrowAnyException();
    }
}
