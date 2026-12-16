package com.idm.test.engine.steps;

import com.idm.test.engine.FixtureFactory;
import com.idm.test.engine.ScenarioEngine;
import com.idm.test.engine.expr.ExpressionEvaluator;
import com.idm.test.engine.model.Scenario;
import com.idm.test.engine.model.StepSpec;
import com.idm.test.engine.result.ScenarioResult;
import com.idm.test.core.engine.TestExecutor;
import com.idm.test.utils.data.TestDataGenerator;
import com.idm.test.engine.functions.AbandonedCalls;
import com.idm.test.engine.functions.FunctionEnvironment;
import com.idm.test.engine.functions.FunctionLibrary;
import com.idm.test.engine.functions.FunctionSource;
import com.idm.test.engine.functions.JavaClassList;
import com.idm.test.engine.spi.FailureKind;
import com.idm.test.engine.spi.FunctionApproval;
import com.idm.test.engine.spi.FunctionEvidence;
import com.idm.test.engine.spi.StepOutcome;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("function.call step")
class FunctionCallStepTest {

    private static final String LIBRARY = """
            function greet(name) { console.log('greeting', name); return 'hello ' + name; }
            function nothing() { }
            function boom() { throw new Error('bad ' + 'thing'); }
            function login(user, password) { return user; }
            function today() { return java.time.LocalDate.of(2026, 1, 1); }
            function readFile() { return new java.io.File('x').getName(); }
            function spin() { while (true) { } }
            function nap() {
              try { java.lang.Thread.sleep(2000); } catch (e) { java.lang.Thread.sleep(1500); }
              return 1;
            }
            function quick() { return 2; }
            """;

    @AfterEach
    void noAbandonedCallLeft() throws InterruptedException {
        // Ruling 4: a test that abandons a call waits here for it to end, so no later test sees it.
        long deadline = System.nanoTime() + Duration.ofSeconds(4).toNanos();
        while (AbandonedCalls.current().isPresent() && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertThat(AbandonedCalls.current()).as("an abandoned call outlived its test").isEmpty();
    }

    private static FunctionCallStep step(FunctionApproval approval, List<String> classes) {
        FunctionLibrary library = FunctionLibrary.load(List.of(new FunctionSource("hr/f.js",
                LIBRARY.getBytes(StandardCharsets.UTF_8))));
        return new FunctionCallStep(new FunctionEnvironment(library, JavaClassList.of(classes), null, Map.of(),
                Duration.ofSeconds(60), "test-library", approval, "run-1"));
    }

    private static FunctionCallStep step() {
        return step(hash -> true, JavaClassList.DEFAULT_PATTERNS);
    }

    private static Map<String, Object> call(String function, Object... args) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("function", function);
        params.put("args", List.of(args));
        return params;
    }

    private static FunctionEvidence evidence(StepOutcome outcome) {
        return (FunctionEvidence) outcome.evidence();
    }

    @Test
    @DisplayName("Success returns the value and records the call")
    void success() {
        StepOutcome outcome = step().execute(call("greet", "ann"), true);

        assertThat(outcome.success()).as(outcome.message()).isTrue();
        assertThat(outcome.value()).isEqualTo("hello ann");
        assertThat(evidence(outcome)).satisfies(evidence -> {
            assertThat(evidence.function()).isEqualTo("greet");
            assertThat(evidence.file()).isEqualTo("hr/f.js");
            assertThat(evidence.field()).isNull();
            assertThat(evidence.expression()).isNull();
            assertThat(evidence.args()).containsExactly("ann");
            assertThat(evidence.result()).isEqualTo("hello ann");
            assertThat(evidence.log()).isEqualTo("greeting ann\n");
            assertThat(evidence.error()).isNull();
            assertThat(evidence.libraryHash()).isEqualTo("test-library");
        });
    }

    @Test
    @DisplayName("A function that throws is a finding, with its file and line")
    void throwsIsFinding() {
        StepOutcome outcome = step().execute(call("boom"), false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.kind()).isEqualTo(FailureKind.FINDING);
        assertThat(outcome.detail().key()).isEqualTo("engine.function.threw");
        assertThat(outcome.message()).contains("bad thing");
        assertThat(evidence(outcome).error()).contains("bad thing");
        assertThat(evidence(outcome).location()).startsWith("functions/hr/f.js:");
    }

    @Test
    @DisplayName("A timeout is a setup problem, with the call recorded as timed out")
    void timeoutIsSetup() {
        Map<String, Object> params = call("spin");
        params.put("timeout", "1s");

        StepOutcome outcome = step().execute(params, false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.kind()).isEqualTo(FailureKind.SETUP);
        assertThat(outcome.detail().key()).isEqualTo("engine.function.timedOut");
        assertThat(evidence(outcome).timedOut()).isTrue();
    }

    @Test
    @DisplayName("While an earlier call is still running, a new call fails at once, as setup")
    void earlierStillRunningIsSetup() {
        FunctionCallStep step = step(hash -> true, List.of("java.lang.Thread"));
        Map<String, Object> nap = call("nap");
        nap.put("timeout", "1s");
        // The interrupt ends the first sleep; the second stands for a Java call that ignores it, so it is abandoned.
        StepOutcome first = step.execute(nap, false);
        assertThat(first.detail().key()).isEqualTo("engine.function.timedOut");
        assertThat(AbandonedCalls.current()).isPresent();

        StepOutcome next = step.execute(call("quick"), false);

        assertThat(next.success()).isFalse();
        assertThat(next.kind()).isEqualTo(FailureKind.SETUP);
        assertThat(next.detail().key()).isEqualTo("engine.function.earlierStillRunning");
    }

    @Test
    @DisplayName("A class outside the allow-list is a setup problem")
    void classNotAllowedIsSetup() {
        StepOutcome outcome = step().execute(call("readFile"), false);

        assertThat(outcome.kind()).isEqualTo(FailureKind.SETUP);
        assertThat(outcome.detail().key()).isEqualTo("engine.function.classNotAllowed");
    }

    @Test
    @DisplayName("A returned Java object is a setup problem")
    void javaObjectIsSetup() {
        StepOutcome outcome = step().execute(call("today"), false);

        assertThat(outcome.kind()).isEqualTo(FailureKind.SETUP);
        assertThat(outcome.detail().key()).isEqualTo("engine.function.javaObject");
    }

    @Test
    @DisplayName("An unapproved library runs nothing and fails as setup")
    void notApprovedIsSetup() {
        StepOutcome outcome = step(FunctionApproval.NONE, JavaClassList.DEFAULT_PATTERNS)
                .execute(call("greet", "ann"), false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.kind()).isEqualTo(FailureKind.SETUP);
        assertThat(outcome.detail().key()).isEqualTo("engine.function.notApproved");
        assertThat(evidence(outcome).log()).isEmpty();
    }

    @Test
    @DisplayName("as: with nothing returned fails; without as: nothing returned is fine")
    void nothingToCapture() {
        StepOutcome captured = step().execute(call("nothing"), true);
        StepOutcome plain = step().execute(call("nothing"), false);

        assertThat(captured.success()).isFalse();
        assertThat(captured.detail().key()).isEqualTo("engine.function.nothingToCapture");
        assertThat(plain.success()).isTrue();
        assertThat(plain.value()).isNull();
    }

    @Test
    @DisplayName("An argument at a secret-named parameter is masked in the evidence, not in the call")
    void argsMaskedBySecretParameterName() {
        StepOutcome outcome = step().execute(call("login", "ann", "s3cret"), true);

        assertThat(outcome.success()).isTrue();
        assertThat(evidence(outcome).args()).containsExactly("ann", "***");
    }

    @Test
    @DisplayName("The engine passes the exception text through; masking known secrets is the runner's job")
    void exceptionTextPassesThroughToTheRunnerMask() {
        StepOutcome outcome = step().execute(call("boom"), false);

        assertThat(outcome.message()).contains("bad thing");
        assertThat(evidence(outcome).error()).isEqualTo(outcome.message());
    }

    @Test
    @DisplayName("It is an action: not retryable, function required, args and timeout accepted")
    void shape() {
        FunctionCallStep step = step();

        assertThat(step.name()).isEqualTo("function.call");
        assertThat(step.retryable()).isFalse();
        assertThat(step.requiredParams()).containsExactly("function");
        assertThat(step.acceptedParams()).containsExactlyInAnyOrder("function", "args", "timeout");
    }

    @Test
    @DisplayName("The engine records a secret-named argument masked, while the function still receives it")
    void recordedParamsMaskSecretArgument() {
        Scenario scenario = new Scenario("s", null, Map.of(), List.of(
                new StepSpec("function.call", new LinkedHashMap<>(call("login", "ann", "s3cret"))),
                new StepSpec("function.call", new LinkedHashMap<>(Map.of("function", "login",
                        "args", List.of("ann", "s3cret"), "as", "who")))),
                List.of(new StepSpec("function.call", new LinkedHashMap<>(call("login", "bob", "pw2")))));
        ScenarioEngine engine = new ScenarioEngine(Map.of("function.call", step()),
                new FixtureFactory(new TestDataGenerator()), new TestExecutor(), Duration.ofSeconds(5),
                Duration.ofMillis(100), new ExpressionEvaluator());

        ScenarioResult result = engine.run(scenario, "s.yaml");

        assertThat(result.success()).as(String.valueOf(result.failureDetail())).isTrue();
        assertThat(result.steps().get(0).resolvedParams().get("args")).isEqualTo(List.of("ann", "***"));
        assertThat(result.steps().get(1).resolvedParams().get("args")).isEqualTo(List.of("ann", "***"));
        assertThat(result.cleanup().get(0).resolvedParams().get("args")).isEqualTo(List.of("bob", "***"));
        assertThat(result.steps().get(0).evidence()).isInstanceOfSatisfying(FunctionEvidence.class,
                evidence -> assertThat(evidence.args()).containsExactly("ann", "***"));
    }
}
