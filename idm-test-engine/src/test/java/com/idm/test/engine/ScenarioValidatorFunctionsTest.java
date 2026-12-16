package com.idm.test.engine;

import com.idm.test.engine.functions.FunctionLibrary;
import com.idm.test.engine.functions.FunctionSource;
import com.idm.test.engine.model.FixtureSpec;
import com.idm.test.engine.model.Scenario;
import com.idm.test.engine.model.StepSpec;
import com.idm.test.engine.spi.StepOutcome;
import com.idm.test.engine.spi.StepType;
import com.idm.test.engine.steps.FunctionCallStep;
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
import static org.assertj.core.api.Assertions.catchThrowable;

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
    void setNameEqualToLibraryFunctionIsRefused() {
        Scenario scenario = scenario(Map.of(), List.of(new StepSpec("set",
                new LinkedHashMap<>(Map.of("samAccountName", "x")))));

        assertThatThrownBy(() -> validator.validate(scenario, "s.yaml"))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(keyOf(e)).isEqualTo("validation.binding.functionName"));
    }

    @Test
    void consoleIsKnownInExpression() {
        Scenario scenario = scenario(Map.of("user", generated()), List.of(step(Map.of(
                "dn", "js:{ console.log(user.firstName), user.firstName }"))));

        assertThatCode(() -> validator.validate(scenario, "s.yaml")).doesNotThrowAnyException();
    }

    @Test
    void libraryFunctionIsKnownInExpression() {
        Scenario scenario = scenario(Map.of("user", generated()), List.of(step(Map.of(
                "dn", "js:{ samAccountName(user.firstName, user.lastName) }"))));

        assertThatCode(() -> validator.validate(scenario, "s.yaml")).doesNotThrowAnyException();
    }

    private final ScenarioValidator callValidator = new ScenarioValidator(
            Map.of("function.call", new FunctionCallStep(null), "ldap.create", ACTION), Set.of("random-user"),
            FunctionLibrary.load(List.of(new FunctionSource("ids.js",
                    "function samAccountName(a, b) { return a + b; }".getBytes(StandardCharsets.UTF_8)))));

    private static Scenario calling(Map<String, Object> params) {
        return scenario(Map.of(), List.of(new StepSpec("function.call", new LinkedHashMap<>(params))));
    }

    private static Throwable refused(ScenarioValidator validator, Scenario scenario) {
        return catchThrowable(() -> validator.validate(scenario, "s.yaml"));
    }

    @Test
    void functionCallOfKnownFunctionIsAccepted() {
        Scenario scenario = calling(Map.of("function", "samAccountName", "args", List.of("a", "b"),
                "timeout", "2m", "as", "id"));

        assertThatCode(() -> callValidator.validate(scenario, "s.yaml")).doesNotThrowAnyException();
    }

    @Test
    void unknownFunctionListsTheKnownNames() {
        Throwable thrown = refused(callValidator, calling(Map.of("function", "nope")));

        assertThat(keyOf(thrown)).isEqualTo("validation.function.unknown");
        assertThat(((ValidationException) thrown).where().orElseThrow().problem().args())
                .containsExactly("nope", "[samAccountName]");
    }

    @Test
    void argsThatIsNotAListIsRefused() {
        Throwable thrown = refused(callValidator, calling(Map.of("function", "samAccountName", "args", "x")));

        assertThat(keyOf(thrown)).isEqualTo("validation.function.argsNotList");
    }

    @Test
    void timeoutWithoutAUnitIsRefused() {
        Throwable thrown = refused(callValidator, calling(Map.of("function", "samAccountName", "timeout", "5")));

        assertThat(keyOf(thrown)).isEqualTo("validation.function.badTimeout");
    }

    @Test
    void waitOnFunctionCallIsRefusedAsForEveryAction() {
        Throwable thrown = refused(callValidator, calling(Map.of("function", "samAccountName", "wait", true)));

        assertThat(keyOf(thrown)).isEqualTo("validation.step.waitOnAction");
    }

    @Test
    void asInCleanupIsRefusedAsForEveryCleanupEntry() {
        Scenario scenario = new Scenario("s", null, Map.of(), List.of(step(Map.of("dn", "cn=a"))), List.of(
                new StepSpec("function.call", new LinkedHashMap<>(Map.of("function", "samAccountName", "as", "x")))));

        assertThat(keyOf(refused(callValidator, scenario))).isEqualTo("validation.cleanup.reserved");
    }

    @Test
    void unknownFunctionInCleanupIsRefused() {
        Scenario scenario = new Scenario("s", null, Map.of(), List.of(step(Map.of("dn", "cn=a"))), List.of(
                new StepSpec("function.call", new LinkedHashMap<>(Map.of("function", "nope")))));

        assertThat(keyOf(refused(callValidator, scenario))).isEqualTo("validation.function.unknown");
    }
}
