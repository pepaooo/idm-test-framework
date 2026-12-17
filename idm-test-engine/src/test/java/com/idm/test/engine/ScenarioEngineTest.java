package com.idm.test.engine;

import com.idm.test.core.engine.TestExecutor;
import com.idm.test.engine.expr.ExpressionEvaluator;
import com.idm.test.engine.model.FixtureSpec;
import com.idm.test.engine.model.Scenario;
import com.idm.test.engine.model.StepSpec;
import com.idm.test.engine.result.CleanupStatus;
import com.idm.test.engine.result.ScenarioResult;
import com.idm.test.engine.result.StepResult;
import com.idm.test.engine.spi.DeferredExpression;
import com.idm.test.engine.spi.Evidence;
import com.idm.test.engine.i18n.KeyedArgumentException;
import com.idm.test.engine.i18n.Messages;
import com.idm.test.engine.spi.LdapEvidence;
import com.idm.test.engine.spi.Message;
import com.idm.test.engine.spi.StepContext;
import com.idm.test.engine.spi.StepOutcome;
import com.idm.test.engine.spi.StepType;
import com.idm.test.utils.data.TestDataGenerator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("ScenarioEngine")
class ScenarioEngineTest {

    private final List<String> events = new ArrayList<>();

    /** Records that it ran. */
    private StepType recordingAction(String name) {
        return new StepType() {
            public String name() { return name; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                events.add("run:" + name + ":" + params.get("dn"));
                return StepOutcome.success("ok");
            }
        };
    }

    private StepType failingAction(String name) {
        return new StepType() {
            public String name() { return name; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                events.add("run:" + name);
                return StepOutcome.failure(name + " went wrong");
            }
        };
    }

    private static Scenario withCleanup(List<StepSpec> steps, StepSpec... cleanup) {
        return new Scenario("Test", null,
                Map.of("user", new FixtureSpec("random-user", Map.of())),
                steps, List.of(cleanup));
    }

    /** Fails the first {@code failures} calls, then succeeds. */
    private StepType eventuallyPassing(String name, int failures) {
        AtomicInteger calls = new AtomicInteger();
        return new StepType() {
            public String name() { return name; }
            public boolean retryable() { return true; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                return calls.getAndIncrement() < failures
                        ? StepOutcome.failure("not yet")
                        : StepOutcome.success("arrived");
            }
        };
    }

    /** Fails with ordinary failures {@code ordinary} times, then with a final failure. */
    private StepType finallyFailing(String name, int ordinary, AtomicInteger calls) {
        return new StepType() {
            public String name() { return name; }
            public boolean retryable() { return true; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                return calls.getAndIncrement() < ordinary
                        ? StepOutcome.failure("not yet")
                        : StepOutcome.finalFailure("cannot ever pass");
            }
        };
    }

    private ScenarioEngine engineWith(StepType... types) {
        Map<String, StepType> registry = new java.util.LinkedHashMap<>();
        for (StepType type : types) {
            registry.put(type.name(), type);
        }
        return new ScenarioEngine(
                registry,
                new FixtureFactory(new TestDataGenerator()),
                new TestExecutor(),
                Duration.ofSeconds(2),
                Duration.ofMillis(50),
                new ExpressionEvaluator());
    }

    private static Scenario scenario(StepSpec... steps) {
        return new Scenario("Test", null,
                Map.of("user", new FixtureSpec("random-user", Map.of())),
                List.of(steps));
    }

    @Test
    @DisplayName("Should run steps in order and interpolate their parameters")
    void testRunsInOrderWithInterpolation() {
        ScenarioEngine engine = engineWith(recordingAction("a"), recordingAction("b"));

        ScenarioResult result = engine.run(scenario(
                new StepSpec("a", Map.of("dn", "first-${user.userId}")),
                new StepSpec("b", Map.of("dn", "second"))), "t.yaml");

        assertThat(result.success()).isTrue();
        assertThat(result.steps()).hasSize(2);
        assertThat(events.get(0)).startsWith("run:a:first-");
        assertThat(events.get(1)).isEqualTo("run:b:second");
        assertThat(result.steps().get(0).resolvedParams().get("dn").toString())
                .doesNotContain("${");
    }

    @Test
    @DisplayName("Should stop at the first failure and skip the rest")
    void testStopsAtFirstFailure() {
        ScenarioEngine engine = engineWith(failingAction("a"), recordingAction("b"));

        ScenarioResult result = engine.run(scenario(
                new StepSpec("a", Map.of("dn", "x")),
                new StepSpec("b", Map.of("dn", "y"))), "t.yaml");

        assertThat(result.success()).isFalse();
        assertThat(result.steps()).hasSize(1);
        assertThat(events).containsExactly("run:a");
        assertThat(result.failureSummary()).contains("a went wrong").contains("t.yaml");
    }

    @Test
    @DisplayName("Should retry a failing assertion until it passes")
    void testRetriesAssertion() {
        ScenarioEngine engine = engineWith(eventuallyPassing("check", 2));

        ScenarioResult result = engine.run(scenario(
                new StepSpec("check", Map.of("dn", "x", "wait", Boolean.TRUE))), "t.yaml");

        assertThat(result.success()).isTrue();
        assertThat(result.steps().get(0).attempts()).isGreaterThanOrEqualTo(3);
    }

    @Test
    @DisplayName("Should give up on an assertion that never passes and report what it saw")
    void testAssertionTimeout() {
        ScenarioEngine engine = engineWith(eventuallyPassing("check", Integer.MAX_VALUE));

        ScenarioResult result = engine.run(scenario(
                new StepSpec("check", Map.of("dn", "x", "wait",
                        Map.of("timeout", "2s", "poll", "1s")))), "t.yaml");

        assertThat(result.success()).isFalse();
        assertThat(result.steps().get(0).attempts()).isGreaterThan(0);
        assertThat(result.steps().get(0).waitedMillis()).isNotNull();
        assertThat(result.failureSummary()).contains("not yet");
    }

    @Test
    @DisplayName("A final failure under wait stops after one attempt and says it was not retried")
    void testFinalFailureStopsWait() {
        AtomicInteger calls = new AtomicInteger();
        ScenarioEngine engine = engineWith(finallyFailing("check", 0, calls));

        ScenarioResult result = engine.run(scenario(
                new StepSpec("check", Map.of("dn", "x", "wait",
                        Map.of("timeout", "10s", "poll", "1s")))), "t.yaml");

        assertThat(result.success()).isFalse();
        assertThat(calls.get()).isEqualTo(1);
        assertThat(result.steps().get(0).attempts()).isEqualTo(1);
        assertThat(result.steps().get(0).waitedMillis()).isLessThan(5_000L);
        assertThat(result.steps().get(0).message())
                .isEqualTo("cannot ever pass (not retried: waiting cannot change this)");
    }

    @Test
    @DisplayName("A final failure after ordinary failures stops at that attempt")
    void testFinalFailureAfterOrdinaryFailures() {
        AtomicInteger calls = new AtomicInteger();
        ScenarioEngine engine = engineWith(finallyFailing("check", 2, calls));

        ScenarioResult result = engine.run(scenario(
                new StepSpec("check", Map.of("dn", "x", "wait", Boolean.TRUE))), "t.yaml");

        assertThat(result.success()).isFalse();
        assertThat(calls.get()).isEqualTo(3);
        assertThat(result.steps().get(0).attempts()).isEqualTo(3);
        assertThat(result.steps().get(0).message()).endsWith("(not retried: waiting cannot change this)");
    }

    @Test
    @DisplayName("An ordinary failure under wait keeps polling and keeps the retry suffix")
    void testOrdinaryFailureStillPolls() {
        ScenarioEngine engine = engineWith(eventuallyPassing("check", Integer.MAX_VALUE));

        ScenarioResult result = engine.run(scenario(
                new StepSpec("check", Map.of("dn", "x", "wait",
                        Map.of("timeout", "2s", "poll", "1s")))), "t.yaml");

        assertThat(result.success()).isFalse();
        assertThat(result.steps().get(0).attempts()).isGreaterThan(1);
        assertThat(result.steps().get(0).message()).endsWith("(last observed value after retrying)");
    }

    @Test
    @DisplayName("A final failure without wait is an ordinary failed step")
    void testFinalFailureWithoutWait() {
        AtomicInteger calls = new AtomicInteger();
        ScenarioEngine engine = engineWith(finallyFailing("check", 0, calls));

        ScenarioResult result = engine.run(scenario(
                new StepSpec("check", Map.of("dn", "x"))), "t.yaml");

        assertThat(result.success()).isFalse();
        assertThat(result.steps().get(0).message()).isEqualTo("cannot ever pass");
        assertThat(result.steps().get(0).attempts()).isNull();
    }

    @Test
    @DisplayName("Only finalFailure is final")
    void testOnlyFinalFailureIsFinal() {
        assertThat(StepOutcome.success("ok").isFinal()).isFalse();
        assertThat(StepOutcome.success("ok", 1).isFinal()).isFalse();
        assertThat(StepOutcome.failure("no").isFinal()).isFalse();
        assertThat(new StepOutcome(false, "no", null).isFinal()).isFalse();
        StepOutcome terminal = StepOutcome.finalFailure("never");
        assertThat(terminal.success()).isFalse();
        assertThat(terminal.value()).isNull();
        assertThat(terminal.isFinal()).isTrue();
    }

    @Test
    @DisplayName("Should fail the step when a param reference can't resolve")
    void testUnresolvableReferenceFailsStep() {
        ScenarioEngine engine = engineWith(recordingAction("a"), recordingAction("b"));

        ScenarioResult result = engine.run(scenario(
                new StepSpec("a", Map.of("dn", "x")),
                new StepSpec("b", Map.of("dn", "${user.bogus}"))), "t.yaml");

        assertThat(result.success()).isFalse();
        assertThat(result.steps()).hasSize(2);
        assertThat(result.steps().get(1).success()).isFalse();
        assertThat(result.steps().get(1).message()).contains("b").contains("bogus");
        assertThat(events).containsExactly("run:a:x");
    }

    @Test
    @DisplayName("Should fail the step (not abort the run) when execute() throws")
    void testThrowingStepFailsButDoesNotAbort() {
        StepType throwing = new StepType() {
            public String name() { return "boom"; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                throw new IllegalStateException("kaboom");
            }
        };
        ScenarioEngine engine = engineWith(recordingAction("a"), throwing);

        ScenarioResult result = engine.run(scenario(
                new StepSpec("a", Map.of("dn", "x")),
                new StepSpec("boom", Map.of("dn", "y"))), "t.yaml");

        assertThat(result.success()).isFalse();
        assertThat(result.steps()).hasSize(2);
        assertThat(result.steps().get(1).success()).isFalse();
        assertThat(result.steps().get(1).message()).contains("boom").contains("kaboom");
        assertThat(events).containsExactly("run:a:x");
    }

    @Test
    @DisplayName("Should report the exception message when a retried assertion throws every attempt")
    void testRetriedAssertionThrowingEveryAttemptReportsMessage() {
        StepType alwaysThrows = new StepType() {
            public String name() { return "check"; }
            public boolean retryable() { return true; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                throw new IllegalStateException("connector unavailable");
            }
        };
        ScenarioEngine engine = engineWith(alwaysThrows);

        ScenarioResult result = engine.run(scenario(
                new StepSpec("check", Map.of("dn", "x", "wait",
                        Map.of("timeout", "1s", "poll", "1s")))),
                "t.yaml");

        assertThat(result.success()).isFalse();
        assertThat(result.steps().get(0).attempts()).isGreaterThan(0);
        assertThat(result.failureSummary())
                .contains("connector unavailable")
                .doesNotContain("before the assertion ran once");
    }

    @Test
    @DisplayName("Should fail with a naming message for an unknown step type")
    void testUnknownStepTypeFails() {
        ScenarioEngine engine = engineWith(recordingAction("a"));

        ScenarioResult result = engine.run(scenario(
                new StepSpec("does.not.exist", Map.of("dn", "x"))), "t.yaml");

        assertThat(result.success()).isFalse();
        assertThat(result.steps().get(0).message())
                .contains("does.not.exist")
                .contains("[a]");
    }

    @Test
    @DisplayName("Should fail when 'wait' is declared on a step type that isn't retryable")
    void testWaitOnNonRetryableStepFails() {
        ScenarioEngine engine = engineWith(recordingAction("a"));

        ScenarioResult result = engine.run(scenario(
                new StepSpec("a", Map.of("dn", "x", "wait", Boolean.TRUE))), "t.yaml");

        assertThat(result.success()).isFalse();
        assertThat(result.steps().get(0).message()).contains("wait").contains("a");
        assertThat(events).isEmpty();
    }

    @Test
    @DisplayName("Should fail with a ScenarioResult, not a thrown exception, when a fixture "
            + "names an unknown generator")
    void testUnknownFixtureGeneratorFailsWithoutThrowing() {
        ScenarioEngine engine = engineWith(recordingAction("a"));

        Scenario scenario = new Scenario("Test", null,
                Map.of("user", new FixtureSpec("randmo-user", Map.of())),
                List.of(new StepSpec("a", Map.of("dn", "x"))));

        ScenarioResult result = engine.run(scenario, "t.yaml");

        assertThat(result.success()).isFalse();
        assertThat(result.steps()).isEmpty();
        assertThat(result.failureSummary()).isNotNull().contains("randmo-user");
        assertThat(events).isEmpty();
    }

    @Test
    @DisplayName("Should report the exception's class name, not the literal \"null\", when a "
            + "retried assertion throws with no message")
    void testRetriedAssertionThrowingWithNullMessageReportsClassName() {
        StepType throwsWithNullMessage = new StepType() {
            public String name() { return "check"; }
            public boolean retryable() { return true; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                throw new IllegalStateException();
            }
        };
        ScenarioEngine engine = engineWith(throwsWithNullMessage);

        ScenarioResult result = engine.run(scenario(
                new StepSpec("check", Map.of("dn", "x", "wait",
                        Map.of("timeout", "1s", "poll", "1s")))),
                "t.yaml");

        assertThat(result.success()).isFalse();
        assertThat(result.steps().get(0).attempts()).isGreaterThan(0);
        assertThat(result.failureSummary()).contains("IllegalStateException");
    }

    /** Returns a fixed value so `as:` has something to bind. */
    private StepType valueProducing(String name, Object value) {
        return new StepType() {
            public String name() { return name; }
            public java.util.Set<String> requiredParams() { return java.util.Set.of("dn"); }
            public java.util.Set<String> acceptedParams() { return java.util.Set.of("dn"); }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                return StepOutcome.success("ok", value);
            }
        };
    }

    @Test
    @DisplayName("Should bind a step's value under its as: name and let later steps read it")
    void testAsCaptureIsVisibleToLaterSteps() {
        List<String> seen = new ArrayList<>();
        StepType reader = new StepType() {
            public String name() { return "reader"; }
            public java.util.Set<String> requiredParams() { return java.util.Set.of("dn"); }
            public java.util.Set<String> acceptedParams() { return java.util.Set.of("dn"); }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                seen.add(String.valueOf(params.get("dn")));
                return StepOutcome.success("ok");
            }
        };
        ScenarioEngine engine = engineWith(valueProducing("maker", "cn=made,ou=users"), reader);

        ScenarioResult result = engine.run(scenario(
                new StepSpec("maker", Map.of("dn", "x", "as", "created")),
                new StepSpec("reader", Map.of("dn", "${created}"))), "t.yaml");

        assertThat(result.success()).isTrue();
        assertThat(seen).containsExactly("cn=made,ou=users");
    }

    @Test
    @DisplayName("Should not pass the as: key through to the step")
    void testAsIsStrippedBeforeTheStepRuns() {
        List<Map<String, Object>> received = new ArrayList<>();
        StepType recorder = new StepType() {
            public String name() { return "recorder"; }
            public java.util.Set<String> requiredParams() { return java.util.Set.of("dn"); }
            public java.util.Set<String> acceptedParams() { return java.util.Set.of("dn"); }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                received.add(params);
                return StepOutcome.success("ok");
            }
        };
        engineWith(recorder).run(scenario(
                new StepSpec("recorder", Map.of("dn", "x", "as", "bound"))), "t.yaml");

        assertThat(received).hasSize(1);
        assertThat(received.get(0)).doesNotContainKey("as");
    }

    /** An assertion whose 'check' is deferred and sees 'attempt' as a binding. */
    private StepType deferredProbe(List<Object> seen) {
        AtomicInteger attempt = new AtomicInteger();
        return new StepType() {
            public String name() { return "probe.verify"; }
            public boolean retryable() { return true; }
            public Set<String> requiredParams() { return Set.of("check"); }
            public Set<String> deferredParams() { return Set.of("check"); }
            public Set<String> deferredBindings() { return Set.of("attempt"); }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                seen.add(params.get("check"));
                DeferredExpression check = (DeferredExpression) params.get("check");
                Object passed = check.evaluate(Map.of("attempt", attempt.incrementAndGet()));
                return Boolean.TRUE.equals(passed) ? StepOutcome.success("ok") : StepOutcome.failure("not yet");
            }
        };
    }

    @Test
    @DisplayName("A deferred parameter reaches the step unevaluated and is evaluated each attempt with scope and bindings")
    void testDeferredParameter() {
        List<Object> seen = new ArrayList<>();
        ScenarioEngine engine = engineWith(deferredProbe(seen));

        ScenarioResult result = engine.run(scenario(
                new StepSpec("set", Map.of("target", 3)),
                new StepSpec("probe.verify", Map.of("check", "js:{ attempt >= target }", "wait", Boolean.TRUE))), "t.yaml");

        assertThat(result.success()).isTrue();
        assertThat(result.steps().get(1).attempts()).isEqualTo(3);
        assertThat(seen).allSatisfy(value -> assertThat(value).isInstanceOf(DeferredExpression.class));
        assertThat(((DeferredExpression) seen.get(0)).source()).isEqualTo("js:{ attempt >= target }");
        assertThat(result.steps().get(1).resolvedParams().get("check")).isEqualTo("js:{ attempt >= target }");
    }

    @Test
    @DisplayName("A deferred list arrives as a list of expressions and is reported as its sources")
    void testDeferredList() {
        List<Object> seen = new ArrayList<>();
        StepType listProbe = new StepType() {
            public String name() { return "probe.verify"; }
            public boolean retryable() { return true; }
            public Set<String> requiredParams() { return Set.of("check"); }
            public Set<String> deferredParams() { return Set.of("check"); }
            public Set<String> deferredBindings() { return Set.of("attempt"); }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                seen.add(params.get("check"));
                return StepOutcome.success("ok");
            }
        };
        ScenarioEngine engine = engineWith(listProbe);

        ScenarioResult result = engine.run(scenario(new StepSpec("probe.verify",
                Map.of("check", List.of("js:{ true }", "js:{ attempt > 0 }")))), "t.yaml");

        assertThat(result.success()).isTrue();
        assertThat((List<?>) seen.get(0)).hasSize(2).allSatisfy(v -> assertThat(v).isInstanceOf(DeferredExpression.class));
        assertThat(result.steps().get(0).resolvedParams().get("check"))
                .isEqualTo(List.of("js:{ true }", "js:{ attempt > 0 }"));
    }

    @Test
    @DisplayName("A binding wins over a scope name of the same name")
    void testBindingWinsOverScope() {
        List<Object> seen = new ArrayList<>();
        ScenarioEngine engine = engineWith(deferredProbe(seen));

        ScenarioResult result = engine.run(scenario(
                new StepSpec("set", Map.of("attempt", 0)),
                new StepSpec("probe.verify", Map.of("check", "js:{ attempt === 1 }"))), "t.yaml");

        assertThat(result.success()).isTrue();
    }

    @Test
    @DisplayName("Should bind a captured map so its fields are reachable by path")
    void testCapturedMapFieldsAreReachable() {
        List<String> seen = new ArrayList<>();
        StepType reader = new StepType() {
            public String name() { return "reader"; }
            public java.util.Set<String> requiredParams() { return java.util.Set.of("dn"); }
            public java.util.Set<String> acceptedParams() { return java.util.Set.of("dn"); }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                seen.add(String.valueOf(params.get("dn")));
                return StepOutcome.success("ok");
            }
        };
        ScenarioEngine engine = engineWith(
                valueProducing("maker", Map.of("id", "42")), reader);

        engine.run(scenario(
                new StepSpec("maker", Map.of("dn", "x", "as", "created")),
                new StepSpec("reader", Map.of("dn", "${created.id}"))), "t.yaml");

        assertThat(seen).containsExactly("42");
    }

    @Test
    @DisplayName("Should bind set: entries and make them readable by later steps")
    void testSetBindsVariables() {
        List<String> seen = new ArrayList<>();
        StepType reader = new StepType() {
            public String name() { return "reader"; }
            public java.util.Set<String> requiredParams() { return java.util.Set.of("dn"); }
            public java.util.Set<String> acceptedParams() { return java.util.Set.of("dn"); }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                seen.add(String.valueOf(params.get("dn")));
                return StepOutcome.success("ok");
            }
        };
        ScenarioEngine engine = engineWith(reader);

        ScenarioResult result = engine.run(scenario(
                new StepSpec("set", Map.of("greeting", "js:{ 'hello ' + user.firstName }")),
                new StepSpec("reader", Map.of("dn", "${greeting}"))), "t.yaml");

        assertThat(result.success()).isTrue();
        assertThat(seen).hasSize(1);
        assertThat(seen.get(0)).startsWith("hello ");
    }

    @Test
    @DisplayName("Should let a set: entry read one bound earlier in the same step")
    void testSetEntriesBindInOrder() {
        List<String> seen = new ArrayList<>();
        StepType reader = new StepType() {
            public String name() { return "reader"; }
            public java.util.Set<String> requiredParams() { return java.util.Set.of("dn"); }
            public java.util.Set<String> acceptedParams() { return java.util.Set.of("dn"); }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                seen.add(String.valueOf(params.get("dn")));
                return StepOutcome.success("ok");
            }
        };
        Map<String, Object> ordered = new java.util.LinkedHashMap<>();
        ordered.put("first", "ada");
        ordered.put("second", "js:{ first.toUpperCase() }");

        engineWith(reader).run(scenario(
                new StepSpec("set", ordered),
                new StepSpec("reader", Map.of("dn", "${second}"))), "t.yaml");

        assertThat(seen).containsExactly("ADA");
    }

    @Test
    @DisplayName("Should record a set: step in the results like any other step")
    void testSetAppearsInResults() {
        ScenarioResult result = engineWith().run(scenario(
                new StepSpec("set", Map.of("a", "1"))), "t.yaml");

        assertThat(result.success()).isTrue();
        assertThat(result.steps()).hasSize(1);
        assertThat(result.steps().get(0).type()).isEqualTo("set");
    }

    @Test
    @DisplayName("Should fail the scenario when a set: expression cannot be evaluated")
    void testSetExpressionFailureIsReported() {
        ScenarioResult result = engineWith().run(scenario(
                new StepSpec("set", Map.of("bad", "js:{ absent.field }"))), "t.yaml");

        assertThat(result.success()).isFalse();
        assertThat(result.failureSummary()).contains("absent");
    }

    @Test
    @DisplayName("Should fail the scenario, naming the step and the as: name, when a step "
            + "declares as: but its outcome carries no value")
    void testNullCaptureFailsTheScenario() {
        // The default shape every step type gets for free: StepOutcome.success(msg) carries a
        // null value(). Binding that under as: would let a later ${created...} reference
        // resolve to the literal text "null" instead of failing loudly.
        StepType noValue = new StepType() {
            public String name() { return "silent"; }
            public java.util.Set<String> requiredParams() { return java.util.Set.of("dn"); }
            public java.util.Set<String> acceptedParams() { return java.util.Set.of("dn"); }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                return StepOutcome.success("ok");
            }
        };
        ScenarioEngine engine = engineWith(noValue);

        ScenarioResult result = engine.run(scenario(
                new StepSpec("silent", Map.of("dn", "x", "as", "created"))), "t.yaml");

        assertThat(result.success()).isFalse();
        assertThat(result.steps().get(0).message()).contains("silent").contains("created");
    }

    @Test
    @DisplayName("Should fail a retried assertion, not bind \"null\", when it finally passes "
            + "with as: set but no value")
    void testNullCaptureFailsARetriedAssertionToo() {
        StepType noValueAssertion = new StepType() {
            public String name() { return "check"; }
            public boolean retryable() { return true; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                return StepOutcome.success("arrived");
            }
        };
        ScenarioEngine engine = engineWith(noValueAssertion);

        ScenarioResult result = engine.run(scenario(
                new StepSpec("check", Map.of("dn", "x", "as", "created", "wait", Boolean.TRUE))),
                "t.yaml");

        assertThat(result.success()).isFalse();
        assertThat(result.steps().get(0).message()).contains("check").contains("created");
    }

    @Test
    @DisplayName("Should bind the value from the attempt that finally passed, when a retried "
            + "step fails twice then succeeds with as: set")
    void testRetriedStepBindsValueFromThePassingAttempt() {
        AtomicInteger calls = new AtomicInteger();
        StepType eventuallyPassingWithValue = new StepType() {
            public String name() { return "check"; }
            public boolean retryable() { return true; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                int attempt = calls.getAndIncrement();
                return attempt < 2
                        ? StepOutcome.failure("not yet")
                        : StepOutcome.success("arrived", "value-from-attempt-" + attempt);
            }
        };
        List<String> seen = new ArrayList<>();
        StepType reader = new StepType() {
            public String name() { return "reader"; }
            public java.util.Set<String> requiredParams() { return java.util.Set.of("dn"); }
            public java.util.Set<String> acceptedParams() { return java.util.Set.of("dn"); }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                seen.add(String.valueOf(params.get("dn")));
                return StepOutcome.success("ok");
            }
        };
        ScenarioEngine engine = engineWith(eventuallyPassingWithValue, reader);

        ScenarioResult result = engine.run(scenario(
                new StepSpec("check", Map.of(
                        "dn", "x", "as", "captured", "wait", Boolean.TRUE)),
                new StepSpec("reader", Map.of("dn", "${captured}"))), "t.yaml");

        assertThat(result.success()).isTrue();
        assertThat(seen).containsExactly("value-from-attempt-2");
    }

    @Test
    @DisplayName("Cleanup runs after the steps, in declaration order")
    void testCleanupRunsAfterStepsInOrder() {
        ScenarioEngine engine = engineWith(recordingAction("a"), recordingAction("b"));

        ScenarioResult result = engine.run(withCleanup(
                List.of(new StepSpec("a", Map.of("dn", "s1"))),
                new StepSpec("a", Map.of("dn", "c1")),
                new StepSpec("b", Map.of("dn", "c2"))), "t.yaml");

        assertThat(result.success()).isTrue();
        assertThat(events).containsExactly("run:a:s1", "run:a:c1", "run:b:c2");
        assertThat(result.cleanup()).extracting(c -> c.status())
                .containsExactly(CleanupStatus.SUCCEEDED, CleanupStatus.SUCCEEDED);
    }

    @Test
    @DisplayName("Cleanup still runs when a step failed")
    void testCleanupRunsAfterAFailedStep() {
        ScenarioEngine engine = engineWith(recordingAction("a"), failingAction("f"));

        ScenarioResult result = engine.run(withCleanup(
                List.of(new StepSpec("a", Map.of("dn", "s1")), new StepSpec("f", Map.of())),
                new StepSpec("a", Map.of("dn", "c1"))), "t.yaml");

        assertThat(result.success()).isFalse();
        assertThat(events).containsExactly("run:a:s1", "run:f", "run:a:c1");
    }

    @Test
    @DisplayName("Every cleanup entry is attempted even after one fails, and the failure fails the scenario")
    void testAllCleanupEntriesAttempted() {
        ScenarioEngine engine = engineWith(recordingAction("a"), failingAction("f"));

        ScenarioResult result = engine.run(withCleanup(
                List.of(new StepSpec("a", Map.of("dn", "s1"))),
                new StepSpec("f", Map.of()),
                new StepSpec("a", Map.of("dn", "c2"))), "t.yaml");

        assertThat(events).containsExactly("run:a:s1", "run:f", "run:a:c2");
        assertThat(result.cleanup()).extracting(c -> c.status())
                .containsExactly(CleanupStatus.FAILED, CleanupStatus.SUCCEEDED);
        assertThat(result.success()).isFalse();
        assertThat(result.failureSummary()).contains("cleanup entry 1 (f)").contains("f went wrong");
    }

    @Test
    @DisplayName("A cleanup entry whose capture was never bound is SKIPPED, and a skip never fails a scenario")
    void testUnboundCaptureSkips() {
        ScenarioEngine engine = engineWith(recordingAction("a"));

        ScenarioResult result = engine.run(withCleanup(
                List.of(new StepSpec("a", Map.of("dn", "s1"))),
                new StepSpec("a", Map.of("dn", "${neverBound}"))), "t.yaml");

        assertThat(events).containsExactly("run:a:s1");
        assertThat(result.cleanup()).singleElement().satisfies(c -> {
            assertThat(c.status()).isEqualTo(CleanupStatus.SKIPPED);
            assertThat(c.message()).contains("neverBound");
        });
        assertThat(result.success()).isTrue();
    }

    @Test
    @DisplayName("A cleanup entry can use a capture a step bound")
    void testCleanupSeesCaptures() {
        ScenarioEngine engine = engineWith(valueProducing("v", "cn=made"), recordingAction("a"));

        ScenarioResult result = engine.run(withCleanup(
                List.of(new StepSpec("v", Map.of("dn", "x", "as", "created"))),
                new StepSpec("a", Map.of("dn", "${created}"))), "t.yaml");

        assertThat(events).containsExactly("run:a:cn=made");
        assertThat(result.cleanup()).singleElement()
                .satisfies(c -> assertThat(c.status()).isEqualTo(CleanupStatus.SUCCEEDED));
    }

    @Test
    @DisplayName("A bad field on a bound name is FAILED, not SKIPPED, so a typo cannot hide as a skip")
    void testBadFieldOnBoundNameFails() {
        ScenarioEngine engine = engineWith(recordingAction("a"));

        ScenarioResult result = engine.run(withCleanup(
                List.of(new StepSpec("a", Map.of("dn", "s1"))),
                new StepSpec("a", Map.of("dn", "${user.bogus}"))), "t.yaml");

        assertThat(result.cleanup()).singleElement().satisfies(c -> {
            assertThat(c.status()).isEqualTo(CleanupStatus.FAILED);
            assertThat(c.message()).contains("bogus");
        });
        assertThat(result.success()).isFalse();
    }

    @Test
    @DisplayName("A step failure leads the summary; cleanup failures follow it")
    void testStepFailureLeadsSummary() {
        ScenarioEngine engine = engineWith(failingAction("f"), failingAction("g"));

        ScenarioResult result = engine.run(withCleanup(
                List.of(new StepSpec("f", Map.of())),
                new StepSpec("g", Map.of())), "t.yaml");

        String summary = result.failureSummary();
        assertThat(summary).contains("f went wrong").contains("g went wrong");
        assertThat(summary.indexOf("f went wrong")).isLessThan(summary.indexOf("g went wrong"));
    }

    @Test
    @DisplayName("A capture that never ran because an earlier step failed leaves cleanup SKIPPED")
    void testCleanupSkipsAfterEarlierStepFailure() {
        ScenarioEngine engine = engineWith(failingAction("f"), valueProducing("v", "cn=made"), recordingAction("a"));

        ScenarioResult result = engine.run(withCleanup(
                List.of(new StepSpec("f", Map.of()),
                        new StepSpec("v", Map.of("dn", "x", "as", "created"))),
                new StepSpec("a", Map.of("dn", "${created}"))), "t.yaml");

        assertThat(result.cleanup()).singleElement()
                .satisfies(c -> assertThat(c.status()).isEqualTo(CleanupStatus.SKIPPED));
        assertThat(events).contains("run:f");
        assertThat(events).doesNotContain("run:a:cn=made");
        assertThat(result.success()).isFalse();
        assertThat(result.failureSummary()).contains("f went wrong");
        assertThat(result.failureSummary()).doesNotContain("cleanup entry");
    }

    @Test
    @DisplayName("A fixture that fails to build still runs cleanup, which SKIPS references to it")
    void testFixtureFailureStillRunsCleanupAsSkipped() {
        ScenarioEngine engine = engineWith(recordingAction("a"));

        Scenario badFixture = new Scenario("Test", null,
                Map.of("user", new FixtureSpec("no-such-generator", Map.of())),
                List.of(new StepSpec("a", Map.of("dn", "s1"))),
                List.of(new StepSpec("a", Map.of("dn", "${user.userId}"))));

        ScenarioResult result = engine.run(badFixture, "t.yaml");

        assertThat(result.cleanup()).singleElement()
                .satisfies(c -> assertThat(c.status()).isEqualTo(CleanupStatus.SKIPPED));
        assertThat(result.success()).isFalse();
        assertThat(result.failureSummary()).contains("fixture setup failed");
    }

    @Test
    @DisplayName("A scenario with no cleanup block reports an empty cleanup list")
    void testNoCleanupMeansEmptyList() {
        ScenarioEngine engine = engineWith(recordingAction("a"));

        ScenarioResult result = engine.run(scenario(new StepSpec("a", Map.of("dn", "s1"))), "t.yaml");

        assertThat(result.cleanup()).isEmpty();
        assertThat(result.success()).isTrue();
    }

    @Test
    @DisplayName("A js: typo in a cleanup parameter is FAILED, not a silent success")
    void testJsTypoInCleanupFails() {
        ScenarioEngine engine = engineWith(recordingAction("a"));

        ScenarioResult result = engine.run(withCleanup(
                List.of(new StepSpec("a", Map.of("dn", "s1"))),
                new StepSpec("a", Map.of("dn", "js:{ user.userid }"))), "t.yaml");

        // Before this fix the cleanup action ran with dn=null and reported SUCCEEDED.
        assertThat(events).containsExactly("run:a:s1");
        assertThat(result.cleanup()).singleElement().satisfies(c -> {
            assertThat(c.status()).isEqualTo(CleanupStatus.FAILED);
            assertThat(c.message()).contains("userid").contains("undefined");
        });
        assertThat(result.success()).isFalse();
    }

    @Test
    @DisplayName("A js: typo in a step parameter fails that step")
    void testJsTypoInStepFails() {
        ScenarioEngine engine = engineWith(recordingAction("a"));

        ScenarioResult result = engine.run(
                scenario(new StepSpec("a", Map.of("dn", "js:{ user.userid }"))), "t.yaml");

        assertThat(events).isEmpty();
        assertThat(result.success()).isFalse();
        assertThat(result.failureSummary()).contains("userid").contains("undefined");
    }

    @Test
    @DisplayName("A cleanup js:{} reading a capture that was never bound is SKIPPED")
    void testCleanupExpressionOnUnboundCaptureSkips() {
        ScenarioEngine engine = engineWith(
                failingAction("f"), valueProducing("v", "cn=made"), recordingAction("a"));

        ScenarioResult result = engine.run(withCleanup(
                List.of(new StepSpec("f", Map.of()),
                        new StepSpec("v", Map.of("dn", "x", "as", "created"))),
                new StepSpec("a", Map.of("dn", "js:{ created + ',ou=users' }"))), "t.yaml");

        assertThat(events).containsExactly("run:f");
        assertThat(result.cleanup()).singleElement().satisfies(c -> {
            assertThat(c.status()).isEqualTo(CleanupStatus.SKIPPED);
            assertThat(c.message()).contains("created");
        });
        assertThat(result.success()).isFalse();
        assertThat(result.failureSummary()).contains("f went wrong").doesNotContain("cleanup entry");
    }

    private static Map<String, Object> params(Object... keyValues) {
        Map<String, Object> params = new java.util.LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            params.put((String) keyValues[i], keyValues[i + 1]);
        }
        return params;
    }

    /** Records the parameters it received. */
    private StepType paramsRecorder(String name, List<Map<String, Object>> seen) {
        return new StepType() {
            public String name() { return name; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                seen.add(Map.copyOf(params));
                return StepOutcome.success("ok");
            }
        };
    }

    @Test
    @DisplayName("A step's description is resolved into its result, and never reaches the step or resolvedParams")
    void testStepDescriptionRecorded() {
        List<Map<String, Object>> seen = new ArrayList<>();
        ScenarioEngine engine = engineWith(paramsRecorder("a", seen));

        ScenarioResult result = engine.run(scenario(
                new StepSpec("a", params("description", "Create ${user.userId}", "dn", "x")),
                new StepSpec("a", params("dn", "y"))), "t.yaml");

        assertThat(result.success()).isTrue();
        assertThat(seen.get(0)).doesNotContainKey("description");
        assertThat(result.steps().get(0).description()).startsWith("Create ").doesNotContain("${");
        assertThat(result.steps().get(0).resolvedParams()).doesNotContainKey("description");
        assertThat(result.steps().get(1).description()).isNull();
    }

    @Test
    @DisplayName("A set: step records its description and binds no 'description' name")
    void testSetDescription() {
        ScenarioEngine engine = engineWith(recordingAction("a"));

        ScenarioResult result = engine.run(scenario(
                new StepSpec("set", params("description", "Pick ${user.userId}", "dn", "z")),
                new StepSpec("a", params("dn", "${dn}"))), "t.yaml");

        assertThat(result.success()).isTrue();
        assertThat(result.steps().get(0).description()).startsWith("Pick ").doesNotContain("${");
        assertThat(result.steps().get(0).resolvedParams()).containsOnlyKeys("dn");
    }

    @Test
    @DisplayName("A description that can't be resolved fails the step, naming 'description'")
    void testUnresolvableDescriptionFailsStep() {
        ScenarioEngine engine = engineWith(recordingAction("a"));

        ScenarioResult result = engine.run(scenario(
                new StepSpec("a", params("description", "for ${nobody.here}", "dn", "x"))), "t.yaml");

        assertThat(result.success()).isFalse();
        assertThat(result.steps().get(0).message()).startsWith("could not resolve 'description': ");
        assertThat(events).isEmpty();
    }

    @Test
    @DisplayName("A step that fails on an unresolvable parameter still records its description resolved")
    void testFailedStepRecordsResolvedDescription() {
        ScenarioEngine engine = engineWith(recordingAction("a"));

        ScenarioResult result = engine.run(scenario(
                new StepSpec("a", params("description", "Create ${user.userId}", "dn", "${nobody.here}"))), "t.yaml");

        assertThat(result.success()).isFalse();
        StepResult step = result.steps().get(0);
        assertThat(step.success()).isFalse();
        assertThat(step.description()).startsWith("Create ").doesNotContain("${");
        assertThat(result.failureSummary()).contains(step.description()).doesNotContain("Create ${");
    }

    @Test
    @DisplayName("Cleanup entries record their description: resolved when they run, as written when skipped")
    void testCleanupDescription() {
        ScenarioEngine engine = engineWith(recordingAction("a"), recordingAction("tidy"));

        ScenarioResult result = engine.run(withCleanup(
                List.of(new StepSpec("a", params("dn", "x"))),
                new StepSpec("tidy", params("description", "Remove ${user.userId}", "dn", "x")),
                new StepSpec("tidy", params("description", "Undo ${never}", "dn", "${never}"))), "t.yaml");

        assertThat(result.cleanup().get(0).description()).startsWith("Remove ").doesNotContain("${");
        assertThat(result.cleanup().get(0).resolvedParams()).doesNotContainKey("description");
        assertThat(result.cleanup().get(1).status()).isEqualTo(CleanupStatus.SKIPPED);
        assertThat(result.cleanup().get(1).description()).isEqualTo("Undo ${never}");
    }

    @Test
    @DisplayName("A description that only names an unbound value does not skip a runnable cleanup entry")
    void testCleanupDescriptionDoesNotCauseSkip() {
        ScenarioEngine engine = engineWith(recordingAction("a"), recordingAction("tidy"));

        ScenarioResult result = engine.run(withCleanup(
                List.of(new StepSpec("a", params("dn", "x"))),
                new StepSpec("tidy", params("description", "Undo ${never}", "dn", "x"))), "t.yaml");

        assertThat(result.cleanup().get(0).status()).isEqualTo(CleanupStatus.SUCCEEDED);
        assertThat(result.cleanup().get(0).description()).isEqualTo("Undo ${never}");
    }

    @Test
    @DisplayName("The scenario's own description is recorded")
    void testScenarioDescriptionRecorded() {
        ScenarioEngine engine = engineWith(recordingAction("a"));

        ScenarioResult result = engine.run(new Scenario("Test", "What this checks",
                Map.of(), List.of(new StepSpec("a", params("dn", "x")))), "t.yaml");

        assertThat(result.description()).isEqualTo("What this checks");
    }

    @Test
    @DisplayName("The failure summary quotes a failing step's or cleanup entry's description, and is unchanged without one")
    void testFailureSummaryQuotesDescription() {
        ScenarioEngine engine = engineWith(failingAction("a"), failingAction("tidy"));

        ScenarioResult described = engine.run(withCleanup(
                List.of(new StepSpec("a", params("description", "Grant roles", "dn", "x"))),
                new StepSpec("tidy", params("description", "Remove it", "dn", "x"))), "t.yaml");
        assertThat(described.failureSummary())
                .isEqualTo("t.yaml, step 1 (a: \"Grant roles\"): a went wrong; "
                        + "t.yaml, cleanup entry 1 (tidy: \"Remove it\"): tidy went wrong");

        ScenarioResult plain = engine.run(scenario(new StepSpec("a", params("dn", "x"))), "t.yaml");
        assertThat(plain.failureSummary()).isEqualTo("t.yaml, step 1 (a): a went wrong");
    }

    private static final Evidence FIRST = LdapEvidence.exists(null, "cn=first", false);
    private static final Evidence LAST = LdapEvidence.exists(null, "cn=last", true);

    @Test
    @DisplayName("A step's evidence is recorded in its result, failed or not")
    void testEvidenceRecorded() {
        StepType probe = new StepType() {
            public String name() { return "probe"; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                return StepOutcome.failure("no").withEvidence(LAST);
            }
        };

        ScenarioResult result = engineWith(probe).run(scenario(new StepSpec("probe", Map.of("dn", "x"))), "t.yaml");

        assertThat(result.steps().get(0).evidence()).isEqualTo(LAST);
    }

    @Test
    @DisplayName("Under wait:, only the last attempt's evidence is kept")
    void testOnlyLastAttemptEvidence() {
        AtomicInteger calls = new AtomicInteger();
        StepType probe = new StepType() {
            public String name() { return "probe"; }
            public boolean retryable() { return true; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                return calls.getAndIncrement() < 2
                        ? StepOutcome.failure("not yet").withEvidence(FIRST)
                        : StepOutcome.success("arrived").withEvidence(LAST);
            }
        };

        ScenarioResult result = engineWith(probe).run(scenario(new StepSpec("probe",
                Map.of("dn", "x", "wait", Map.of("timeout", "5s", "poll", "1s")))), "t.yaml");

        assertThat(result.steps().get(0).attempts()).isEqualTo(3);
        assertThat(result.steps().get(0).evidence()).isEqualTo(LAST);
    }

    @Test
    @DisplayName("A step that throws records no evidence")
    void testThrowingStepHasNoEvidence() {
        StepType probe = new StepType() {
            public String name() { return "probe"; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                throw new IllegalStateException("boom");
            }
        };

        ScenarioResult result = engineWith(probe).run(scenario(new StepSpec("probe", Map.of("dn", "x"))), "t.yaml");

        assertThat(result.steps().get(0).evidence()).isNull();
    }

    @Test
    @DisplayName("A missing as: capture keeps the step's evidence")
    void testMissingCaptureKeepsEvidence() {
        StepType probe = new StepType() {
            public String name() { return "probe"; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                return StepOutcome.success("ok").withEvidence(LAST);
            }
        };

        ScenarioResult result = engineWith(probe).run(scenario(
                new StepSpec("probe", Map.of("dn", "x", "as", "v"))), "t.yaml");

        assertThat(result.steps().get(0).success()).isFalse();
        assertThat(result.steps().get(0).evidence()).isEqualTo(LAST);
    }

    @Test
    @DisplayName("A recursive expression in a parameter fails its step; cleanup still runs and a result is recorded")
    void testRecursiveExpressionFailsStep() {
        ScenarioEngine engine = engineWith(recordingAction("a"), recordingAction("undo"));

        ScenarioResult result = engine.run(withCleanup(
                List.of(new StepSpec("a", Map.of("dn", "js:{ (function f() { return 1 + f(); })() }"))),
                new StepSpec("undo", Map.of("dn", "x"))), "t.yaml");

        assertThat(result.success()).isFalse();
        assertThat(result.steps().get(0).success()).isFalse();
        assertThat(result.steps().get(0).message()).contains("recursed too deeply");
        assertThat(events).contains("run:undo:x");
    }

    /** A stand-in for a converted step: any existing key will do. */
    private static final Message PROBE = Message.of("engine.wait.lastObserved", "probe");

    /** Fails every attempt with {@link #PROBE}, as an ordinary or a final failure. */
    private static StepType keyedFailing(String name, boolean isFinal) {
        return new StepType() {
            public String name() { return name; }
            public boolean retryable() { return true; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                return isFinal ? StepOutcome.finalFailure(PROBE) : StepOutcome.failure(PROBE);
            }
        };
    }

    @Test
    @DisplayName("A step's keyed message reaches its result with the key and arguments")
    void testKeyedMessageRecorded() {
        ScenarioResult result = engineWith(keyedFailing("keyed", false)).run(scenario(
                new StepSpec("keyed", Map.of("dn", "x"))), "t.yaml");

        assertThat(result.steps().get(0).message()).isEqualTo("probe (last observed value after retrying)");
        assertThat(result.steps().get(0).messageKey()).isEqualTo("engine.wait.lastObserved");
        assertThat(result.steps().get(0).messageArgs()).containsExactly("probe");
    }

    @Test
    @DisplayName("The wait suffix is keyed and wraps the step's own message, so both translate")
    void testWaitSuffixIsKeyed() {
        ScenarioResult result = engineWith(keyedFailing("keyed", false)).run(scenario(
                new StepSpec("keyed", Map.of("dn", "x", "wait", Map.of("timeout", "1s", "poll", "1s")))), "t.yaml");

        StepResult step = result.steps().get(0);
        assertThat(step.messageKey()).isEqualTo("engine.wait.lastObserved");
        assertThat(step.messageArgs()).containsExactly(PROBE);
        assertThat(step.message())
                .isEqualTo("probe (last observed value after retrying) (last observed value after retrying)");
        assertThat(Messages.render(step.messageDetail(), Locale.of("es")))
                .isEqualTo("probe (último valor observado tras reintentar) (último valor observado tras reintentar)");
    }

    @Test
    @DisplayName("The not-retried suffix is keyed and wraps the step's own message")
    void testNotRetriedSuffixIsKeyed() {
        ScenarioResult result = engineWith(keyedFailing("keyed", true)).run(scenario(
                new StepSpec("keyed", Map.of("dn", "x", "wait", Map.of("timeout", "10s", "poll", "1s")))), "t.yaml");

        StepResult step = result.steps().get(0);
        assertThat(step.messageKey()).isEqualTo("engine.wait.notRetried");
        assertThat(step.messageArgs()).containsExactly(PROBE);
        assertThat(step.message())
                .isEqualTo("probe (last observed value after retrying) (not retried: waiting cannot change this)");
        assertThat(Messages.render(step.messageDetail(), Locale.of("es")))
                .endsWith("(sin reintentos: esperar no puede cambiar este resultado)");
    }

    @Test
    @DisplayName("A plain-text failure under wait still gets a keyed suffix, with the text as its argument")
    void testPlainTextUnderWaitIsKeyed() {
        ScenarioResult result = engineWith(eventuallyPassing("check", Integer.MAX_VALUE)).run(scenario(
                new StepSpec("check", Map.of("dn", "x", "wait", Map.of("timeout", "1s", "poll", "1s")))), "t.yaml");

        StepResult step = result.steps().get(0);
        assertThat(step.message()).isEqualTo("not yet (last observed value after retrying)");
        assertThat(step.messageKey()).isEqualTo("engine.wait.lastObserved");
        assertThat(step.messageArgs()).containsExactly("not yet");
        assertThat(Messages.render(step.messageDetail(), Locale.of("es")))
                .isEqualTo("not yet (último valor observado tras reintentar)");
    }

    @Test
    @DisplayName("A passing step under wait keeps its own keyed message, without a suffix")
    void testPassingUnderWaitKeepsKey() {
        StepType passing = new StepType() {
            public String name() { return "keyed"; }
            public boolean retryable() { return true; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                return StepOutcome.success(PROBE);
            }
        };
        ScenarioResult result = engineWith(passing).run(scenario(
                new StepSpec("keyed", Map.of("dn", "x", "wait", Boolean.TRUE))), "t.yaml");

        StepResult step = result.steps().get(0);
        assertThat(step.success()).isTrue();
        assertThat(step.message()).isEqualTo("probe (last observed value after retrying)");
        assertThat(step.messageKey()).isEqualTo("engine.wait.lastObserved");
        assertThat(step.messageArgs()).containsExactly("probe");
    }

    @Test
    @DisplayName("A cleanup entry's keyed message reaches its result with the key and arguments")
    void testKeyedCleanupMessageRecorded() {
        ScenarioResult result = engineWith(recordingAction("a"), keyedFailing("keyed", false)).run(withCleanup(
                List.of(new StepSpec("a", Map.of("dn", "x"))),
                new StepSpec("keyed", Map.of("dn", "x"))), "t.yaml");

        assertThat(result.cleanup().get(0).status()).isEqualTo(CleanupStatus.FAILED);
        assertThat(result.cleanup().get(0).message()).isEqualTo("probe (last observed value after retrying)");
        assertThat(result.cleanup().get(0).messageKey()).isEqualTo("engine.wait.lastObserved");
        assertThat(result.cleanup().get(0).messageArgs()).containsExactly("probe");
    }

    @Test
    @DisplayName("A plain-text step leaves the key and arguments out")
    void testPlainTextHasNoKey() {
        ScenarioResult result = engineWith(failingAction("f")).run(scenario(
                new StepSpec("f", Map.of("dn", "x"))), "t.yaml");

        assertThat(result.steps().get(0).messageKey()).isNull();
        assertThat(result.steps().get(0).messageArgs()).isNull();
        assertThat(result.steps().get(0).messageDetail()).isNull();
    }

    private static final Locale ES = Locale.of("es");

    @Test
    @DisplayName("A step that throws on an unresolvable reference reads in Spanish, English unchanged")
    void testStepThrewRendersInSpanish() {
        ScenarioResult result = engineWith(recordingAction("a")).run(scenario(
                new StepSpec("a", Map.of("dn", "${user.nope}"))), "t.yaml");

        StepResult step = result.steps().get(0);
        assertThat(step.message())
                .isEqualTo("step 'a' threw IllegalArgumentException: cannot resolve ${user.nope} — no value for 'nope'");
        assertThat(Messages.render(step.messageDetail(), ES))
                .isEqualTo("el paso 'a' lanzó IllegalArgumentException: no se puede resolver ${user.nope}"
                        + " — no hay valor para 'nope'");
    }

    @Test
    @DisplayName("Fixture setup, capture and cleanup messages read in Spanish")
    void testEngineMessagesRenderInSpanish() {
        Scenario badFixture = new Scenario("Test", null,
                Map.of("user", new FixtureSpec("randmo-user", Map.of())),
                List.of(new StepSpec("a", Map.of("dn", "x"))));
        ScenarioResult fixture = engineWith(recordingAction("a")).run(badFixture, "t.yaml");
        assertThat(fixture.failureDetail())
                .isEqualTo("fixture setup failed: unknown generator 'randmo-user'. Available: [random-user]");
        assertThat(fixture.failureSummary(ES)).isEqualTo("t.yaml: la preparación de fixtures falló:"
                + " generador desconocido 'randmo-user'. Disponibles: [random-user]");

        StepType silent = new StepType() {
            public String name() { return "silent"; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                return StepOutcome.success("ok");
            }
        };
        ScenarioResult capture = engineWith(silent).run(scenario(
                new StepSpec("silent", Map.of("dn", "x", "as", "created"))), "t.yaml");
        assertThat(capture.steps().get(0).message())
                .isEqualTo("step 'silent' declares as: 'created' but produced no value to capture");
        assertThat(Messages.render(capture.steps().get(0).messageDetail(), ES))
                .isEqualTo("el paso 'silent' declara as: 'created' pero no produjo ningún valor que capturar");

        ScenarioResult cleanup = engineWith(failingAction("a"), recordingAction("b")).run(withCleanup(
                List.of(new StepSpec("a", Map.of("dn", "x"))),
                new StepSpec("b", Map.of("dn", "${never.dn}"))), "t.yaml");
        assertThat(cleanup.cleanup().get(0).message())
                .isEqualTo("skipped: [never] never bound, so what this would clean up never happened");
        assertThat(Messages.render(cleanup.cleanup().get(0).messageDetail(), ES))
                .isEqualTo("omitida: [never] nunca se asignó, así que lo que esto limpiaría nunca ocurrió");
    }

    @Test
    @DisplayName("Unknown step types and a set: step read in Spanish")
    void testUnknownTypeAndSetRenderInSpanish() {
        ScenarioResult set = engineWith(recordingAction("a")).run(scenario(
                new StepSpec("set", Map.of("x", "1")),
                new StepSpec("nope", Map.of())), "t.yaml");

        assertThat(set.steps().get(0).message()).isEqualTo("bound [x]");
        assertThat(Messages.render(set.steps().get(0).messageDetail(), ES)).isEqualTo("se asignó [x]");
        assertThat(set.steps().get(1).message()).isEqualTo("unknown step type 'nope'. Available: [a]");
        assertThat(Messages.render(set.steps().get(1).messageDetail(), ES))
                .isEqualTo("tipo de paso desconocido 'nope'. Disponibles: [a]");
    }

    @Test
    @DisplayName("A keyed IllegalArgumentException is still named IllegalArgumentException at every engine site")
    void testKeyedArgumentExceptionKeepsItsName() {
        StepType throwing = new StepType() {
            public String name() { return "probe"; }
            public boolean retryable() { return true; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                throw new KeyedArgumentException(Message.of("engine.ref.unresolved", "${x}", "x"));
            }
        };
        ScenarioResult waited = engineWith(throwing).run(scenario(
                new StepSpec("probe", Map.of("dn", "x", "wait", Map.of("timeout", "1s", "poll", "1s")))), "t.yaml");
        assertThat(waited.steps().get(0).message()).isEqualTo(
                "threw IllegalArgumentException: cannot resolve ${x} — no value for 'x' (last observed value after retrying)");
        assertThat(Messages.render(waited.steps().get(0).messageDetail(), ES)).isEqualTo(
                "lanzó IllegalArgumentException: no se puede resolver ${x} — no hay valor para 'x'"
                        + " (último valor observado tras reintentar)");

        ScenarioResult cleanup = engineWith(recordingAction("a")).run(withCleanup(
                List.of(new StepSpec("a", Map.of("dn", "x"))),
                new StepSpec("a", Map.of("dn", "${user.nope}"))), "t.yaml");
        assertThat(cleanup.cleanup().get(0).message())
                .isEqualTo("cleanup 'a' threw IllegalArgumentException: cannot resolve ${user.nope} — no value for 'nope'");
        assertThat(Messages.render(cleanup.cleanup().get(0).messageDetail(), ES)).isEqualTo(
                "la limpieza 'a' lanzó IllegalArgumentException: no se puede resolver ${user.nope} — no hay valor para 'nope'");
    }

    private StepType returning(String name, boolean retryable, StepOutcome outcome) {
        return new StepType() {
            public String name() { return name; }
            public boolean retryable() { return retryable; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                return outcome;
            }
        };
    }

    @Test
    @DisplayName("A step's own failure is a finding; a final failure or an unknown type is a setup problem")
    void testFailureKinds() {
        ScenarioResult finding = engineWith(failingAction("a")).run(scenario(
                new StepSpec("a", Map.of())), "t.yaml");
        assertThat(finding.steps().get(0).failureKind()).isEqualTo("FINDING");

        ScenarioResult setup = engineWith(returning("a", false, StepOutcome.finalFailure("bad param")))
                .run(scenario(new StepSpec("a", Map.of())), "t.yaml");
        assertThat(setup.steps().get(0).failureKind()).isEqualTo("SETUP");

        ScenarioResult unknown = engineWith().run(scenario(new StepSpec("nope", Map.of())), "t.yaml");
        assertThat(unknown.steps().get(0).failureKind()).isEqualTo("SETUP");

        ScenarioResult passed = engineWith(recordingAction("a")).run(scenario(
                new StepSpec("a", Map.of())), "t.yaml");
        assertThat(passed.steps().get(0).failureKind()).isNull();
    }

    @Test
    @DisplayName("A step that throws is a setup problem, with or without wait")
    void testThrownIsSetup() {
        StepType throwing = new StepType() {
            public String name() { return "boom"; }
            public boolean retryable() { return true; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                throw new IllegalStateException("kaput");
            }
        };

        ScenarioResult plain = engineWith(throwing).run(scenario(new StepSpec("boom", Map.of())), "t.yaml");
        assertThat(plain.steps().get(0).failureKind()).isEqualTo("SETUP");

        ScenarioResult waited = engineWith(throwing).run(scenario(new StepSpec("boom",
                Map.of("wait", Map.of("timeout", "1s", "poll", "1s")))), "t.yaml");
        assertThat(waited.steps().get(0).success()).isFalse();
        assertThat(waited.steps().get(0).attempts()).as("the wait ran").isNotNull();
        assertThat(waited.steps().get(0).failureKind()).isEqualTo("SETUP");
    }

    @Test
    @DisplayName("Under wait the last outcome's kind is kept, through both message suffixes")
    void testWaitKeepsKind() {
        ScenarioResult unreachable = engineWith(returning("check", true,
                StepOutcome.failure("connection refused", com.idm.test.core.model.ErrorType.NETWORK_ERROR)))
                .run(scenario(new StepSpec("check",
                        Map.of("wait", Map.of("timeout", "1s", "poll", "1s")))), "t.yaml");
        assertThat(unreachable.steps().get(0).attempts()).as("the wait ran").isNotNull();
        assertThat(unreachable.steps().get(0).failureKind()).isEqualTo("SETUP");

        ScenarioResult mismatch = engineWith(returning("check", true, StepOutcome.failure("not yet")))
                .run(scenario(new StepSpec("check",
                        Map.of("wait", Map.of("timeout", "1s", "poll", "1s")))), "t.yaml");
        assertThat(mismatch.steps().get(0).failureKind()).isEqualTo("FINDING");

        ScenarioResult terminal = engineWith(returning("check", true, StepOutcome.finalFailure("never")))
                .run(scenario(new StepSpec("check",
                        Map.of("wait", Map.of("timeout", "1s", "poll", "1s")))), "t.yaml");
        assertThat(terminal.steps().get(0).attempts()).as("the wait ran").isEqualTo(1);
        assertThat(terminal.steps().get(0).failureKind()).isEqualTo("SETUP");
    }

    @Test
    @DisplayName("A failing cleanup entry is a finding: something may be left in the lab")
    void testCleanupFailureIsFinding() {
        ScenarioResult result = engineWith(recordingAction("a"), returning("undo", false,
                StepOutcome.failure("unreachable", com.idm.test.core.model.ErrorType.NETWORK_ERROR)))
                .run(withCleanup(List.of(new StepSpec("a", Map.of())),
                        new StepSpec("undo", Map.of()),
                        new StepSpec("undo", Map.of("dn", "${never}")),
                        new StepSpec("a", Map.of())), "t.yaml");

        assertThat(result.cleanup().get(0).status()).isEqualTo(CleanupStatus.FAILED);
        assertThat(result.cleanup().get(0).failureKind()).isEqualTo("FINDING");
        assertThat(result.cleanup().get(1).status()).isEqualTo(CleanupStatus.SKIPPED);
        assertThat(result.cleanup().get(1).failureKind()).isNull();
        assertThat(result.cleanup().get(2).failureKind()).isNull();
    }

    // --- ITF-56: run listener, stop and waiting history ---

    /** An engine that polls fast, so a wait can try many times in a short test. */
    private static ScenarioEngine fastEngine(Duration timeout, StepType... types) {
        Map<String, StepType> registry = new java.util.LinkedHashMap<>();
        for (StepType type : types) {
            registry.put(type.name(), type);
        }
        return new ScenarioEngine(registry, new FixtureFactory(new TestDataGenerator()), new TestExecutor(),
                timeout, Duration.ofMillis(1), new ExpressionEvaluator());
    }

    /** Fails with the message {@code messages.apply(call)} (calls from 1) until {@code passOn}, then passes. */
    private static StepType observing(String name, java.util.function.IntFunction<String> messages, int passOn,
                                      Runnable onCall) {
        AtomicInteger calls = new AtomicInteger();
        return new StepType() {
            public String name() { return name; }
            public boolean retryable() { return true; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                int call = calls.incrementAndGet();
                onCall.run();
                return call >= passOn ? StepOutcome.success("arrived") : StepOutcome.failure(messages.apply(call));
            }
        };
    }

    /** Records every listener call as text. */
    private static class RecordingListener implements com.idm.test.engine.spi.RunListener {
        final List<String> calls = new java.util.concurrent.CopyOnWriteArrayList<>();

        public void stepStarted(int index, String type, String description) {
            calls.add("started:" + index + ":" + type + ":" + description);
        }

        public void attempt(int index, int attempt, long elapsedMillis, String message) {
            calls.add("attempt:" + index + ":" + attempt + ":" + message);
        }

        public void stepFinished(StepResult result) {
            calls.add("finished:" + result.index() + ":" + result.success());
        }

        public void cleanupFinished(com.idm.test.engine.result.CleanupResult result) {
            calls.add("cleanup:" + result.index() + ":" + result.status());
        }
    }

    @Test
    @DisplayName("The listener hears each step start and finish in order, and each try under wait")
    void testListener() {
        RecordingListener listener = new RecordingListener();
        ScenarioEngine engine = engineWith(recordingAction("a"), eventuallyPassing("check", 2));

        ScenarioResult result = engine.run(withCleanup(List.of(
                        new StepSpec("a", Map.of("dn", "x", "description", "Create")),
                        new StepSpec("check", Map.of("dn", "x", "wait", Boolean.TRUE))),
                new StepSpec("a", Map.of("dn", "y"))), "t.yaml", listener, () -> false);

        assertThat(result.success()).isTrue();
        assertThat(listener.calls).containsExactly(
                "started:0:a:Create", "finished:0:true",
                "started:1:check:null",
                "attempt:1:1:not yet", "attempt:1:2:not yet", "attempt:1:3:arrived",
                "finished:1:true",
                "cleanup:0:SUCCEEDED");
        assertThat(result.steps().get(1).attempts()).isEqualTo(3);
        assertThat(result.stopped()).isFalse();
        assertThat(result.skippedCleanup()).isEmpty();
    }

    @Test
    @DisplayName("Waiting history keeps one entry for a value that never changes, whatever the number of tries")
    void testWaitHistoryUnchanged() {
        ScenarioResult result = fastEngine(Duration.ofMillis(300),
                observing("check", call -> "status=PENDING", Integer.MAX_VALUE, () -> { }))
                .run(scenario(new StepSpec("check", Map.of("wait", Boolean.TRUE))), "t.yaml");

        StepResult step = result.steps().get(0);
        assertThat(step.attempts()).isGreaterThan(1);
        assertThat(step.waitHistory()).hasSize(1);
        assertThat(step.waitHistory().get(0).attempt()).isEqualTo(1);
        assertThat(step.waitHistory().get(0).message()).isEqualTo("status=PENDING");
    }

    @Test
    @DisplayName("Waiting history records the try on which the value changed")
    void testWaitHistoryChanged() {
        ScenarioResult result = fastEngine(Duration.ofMillis(300),
                observing("check", call -> call < 3 ? "status=PENDING" : "status=LOCKED", Integer.MAX_VALUE, () -> { }))
                .run(scenario(new StepSpec("check", Map.of("wait", Boolean.TRUE))), "t.yaml");

        List<com.idm.test.engine.spi.WaitObservation> history = result.steps().get(0).waitHistory();
        assertThat(history).hasSize(2);
        assertThat(history.get(0).attempt()).isEqualTo(1);
        assertThat(history.get(1).attempt()).isEqualTo(3);
        assertThat(history.get(1).message()).isEqualTo("status=LOCKED");
        assertThat(history.get(1).elapsedMillis()).isGreaterThanOrEqualTo(history.get(0).elapsedMillis());
    }

    @Test
    @DisplayName("Waiting history is capped at 50 entries of at most 300 characters; no history without wait")
    void testWaitHistoryCap() {
        String longText = "x".repeat(1000);
        ScenarioResult result = fastEngine(Duration.ofSeconds(30),
                observing("check", call -> call + longText, 80, () -> { }),
                recordingAction("a"))
                .run(scenario(new StepSpec("check", Map.of("wait", Boolean.TRUE)),
                        new StepSpec("a", Map.of())), "t.yaml");

        StepResult step = result.steps().get(0);
        assertThat(step.attempts()).isEqualTo(80);
        assertThat(step.waitHistory()).hasSize(50);
        assertThat(step.waitHistory()).allSatisfy(entry -> assertThat(entry.message().length()).isLessThanOrEqualTo(300));
        assertThat(result.steps().get(1).waitHistory()).as("did not wait").isNull();
    }

    @Test
    @DisplayName("Stop during a wait ends the step as a setup problem, runs nothing more and skips the cleanup")
    void testStopDuringWait() {
        java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean();
        AtomicInteger tries = new AtomicInteger();
        RecordingListener listener = new RecordingListener();
        StepType create = returning("create", false, StepOutcome.success("created", "cn=ada,ou=users"));
        StepType check = observing("check", call -> "not yet", Integer.MAX_VALUE, () -> {
            if (tries.incrementAndGet() == 3) {
                stop.set(true);
            }
        });
        ScenarioEngine engine = fastEngine(Duration.ofSeconds(30), create, check, recordingAction("a"),
                recordingAction("undo"));

        ScenarioResult result = engine.run(withCleanup(List.of(
                        new StepSpec("create", Map.of("as", "createdDn")),
                        new StepSpec("check", Map.of("wait", Boolean.TRUE)),
                        new StepSpec("a", Map.of("dn", "later"))),
                new StepSpec("undo", Map.of("dn", "${createdDn}", "description", "Remove ${createdDn}")),
                new StepSpec("undo", Map.of("dn", "${never}"))), "t.yaml", listener, stop::get);

        assertThat(result.success()).isFalse();
        assertThat(result.stopped()).isTrue();
        assertThat(result.steps()).hasSize(2);
        StepResult stopped = result.steps().get(1);
        assertThat(stopped.success()).isFalse();
        assertThat(stopped.failureKind()).isEqualTo("SETUP");
        assertThat(stopped.messageKey()).isEqualTo("engine.run.stopped");
        assertThat(stopped.message()).isEqualTo("Stopped — cleanup did not run");
        assertThat(Messages.render(stopped.messageDetail(), ES)).isEqualTo("Detenido: la limpieza no se ejecutó");
        assertThat(stopped.attempts()).isEqualTo(3);
        assertThat(events).as("later steps and cleanup did not run").isEmpty();
        assertThat(result.cleanup()).isEmpty();
        assertThat(result.skippedCleanup()).hasSize(2);
        assertThat(result.skippedCleanup()).allSatisfy(entry -> {
            assertThat(entry.status()).isEqualTo(CleanupStatus.SKIPPED);
            assertThat(entry.messageKey()).isEqualTo("engine.run.stopped");
            assertThat(entry.failureKind()).isNull();
        });
        assertThat(result.skippedCleanup().get(0).resolvedParams()).containsEntry("dn", "cn=ada,ou=users");
        assertThat(result.skippedCleanup().get(0).description()).isEqualTo("Remove cn=ada,ou=users");
        assertThat(result.skippedCleanup().get(1).resolvedParams()).as("raw when unresolvable")
                .containsEntry("dn", "${never}");
        assertThat(result.failureKind()).isEqualTo(com.idm.test.engine.spi.FailureKind.SETUP);
        assertThat(listener.calls).contains("finished:1:false").noneMatch(call -> call.startsWith("cleanup:"))
                .noneMatch(call -> call.startsWith("started:2"));
    }

    @Test
    @DisplayName("Stop between steps records the next step as stopped without running it")
    void testStopBetweenSteps() {
        ScenarioEngine engine = engineWith(recordingAction("a"), recordingAction("b"));

        ScenarioResult result = engine.run(withCleanup(List.of(
                        new StepSpec("a", Map.of("dn", "1")),
                        new StepSpec("b", Map.of("dn", "2"))),
                new StepSpec("a", Map.of("dn", "undo"))), "t.yaml", com.idm.test.engine.spi.RunListener.NONE,
                () -> !events.isEmpty());

        assertThat(events).containsExactly("run:a:1");
        assertThat(result.stopped()).isTrue();
        assertThat(result.steps()).hasSize(2);
        assertThat(result.steps().get(1).messageKey()).isEqualTo("engine.run.stopped");
        assertThat(result.steps().get(1).type()).isEqualTo("b");
        assertThat(result.skippedCleanup()).hasSize(1);
        assertThat(result.skippedCleanup().get(0).resolvedParams()).containsEntry("dn", "undo");
    }

    @Test
    @DisplayName("Stop after the last step still skips the cleanup and fails the scenario")
    void testStopBeforeCleanup() {
        java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean();
        RecordingListener listener = new RecordingListener() {
            @Override
            public void stepFinished(StepResult result) {
                super.stepFinished(result);
                stop.set(true);
            }
        };
        ScenarioResult result = engineWith(recordingAction("a")).run(withCleanup(
                        List.of(new StepSpec("a", Map.of("dn", "1"))), new StepSpec("a", Map.of("dn", "undo"))),
                "t.yaml", listener, stop::get);

        assertThat(result.success()).isFalse();
        assertThat(result.stopped()).isTrue();
        assertThat(result.steps()).hasSize(1);
        assertThat(result.cleanup()).isEmpty();
        assertThat(result.skippedCleanup()).hasSize(1);
        assertThat(result.failureDetailKey()).isEqualTo("engine.run.stopped");
        assertThat(result.failureKind()).isEqualTo(com.idm.test.engine.spi.FailureKind.SETUP);
        assertThat(result.failureSummary()).contains("Stopped — cleanup did not run");
    }

    @Test
    @DisplayName("A listener that throws changes nothing: the wait passes, every cleanup entry runs, a result comes back")
    void testThrowingListener() {
        com.idm.test.engine.spi.RunListener throwing = new com.idm.test.engine.spi.RunListener() {
            public void stepStarted(int index, String type, String description) {
                throw new IllegalStateException("started");
            }

            public void attempt(int index, int attempt, long elapsedMillis, String message) {
                throw new IllegalStateException("attempt");
            }

            public void stepFinished(StepResult result) {
                throw new IllegalStateException("finished");
            }

            public void cleanupFinished(com.idm.test.engine.result.CleanupResult result) {
                throw new IllegalStateException("cleanup");
            }
        };
        ScenarioEngine engine = engineWith(eventuallyPassing("check", 2), recordingAction("undo"));

        ScenarioResult result = engine.run(withCleanup(List.of(
                        new StepSpec("check", Map.of("wait", Boolean.TRUE))),
                new StepSpec("undo", Map.of("dn", "1")),
                new StepSpec("undo", Map.of("dn", "2"))), "t.yaml", throwing, () -> false);

        assertThat(result).isNotNull();
        assertThat(result.success()).isTrue();
        assertThat(result.steps().get(0).success()).isTrue();
        assertThat(result.steps().get(0).attempts()).isEqualTo(3);
        assertThat(result.cleanup()).extracting(com.idm.test.engine.result.CleanupResult::status)
                .containsExactly(CleanupStatus.SUCCEEDED, CleanupStatus.SUCCEEDED);
        assertThat(events).containsExactly("run:undo:1", "run:undo:2");
    }

    @Test
    @DisplayName("Stop during a long poll interval is noticed within a fraction of a second")
    void testStopIsImmediate() {
        java.util.concurrent.atomic.AtomicLong firstTry = new java.util.concurrent.atomic.AtomicLong();
        StepType check = observing("check", call -> "not yet", Integer.MAX_VALUE,
                () -> firstTry.compareAndSet(0, System.currentTimeMillis()));
        ScenarioEngine engine = new ScenarioEngine(Map.of("check", check),
                new FixtureFactory(new TestDataGenerator()), new TestExecutor(),
                Duration.ofSeconds(60), Duration.ofSeconds(5), new ExpressionEvaluator());

        long started = System.currentTimeMillis();
        ScenarioResult result = engine.run(scenario(new StepSpec("check", Map.of("wait", Boolean.TRUE))), "t.yaml",
                com.idm.test.engine.spi.RunListener.NONE,
                () -> firstTry.get() != 0 && System.currentTimeMillis() - firstTry.get() > 100);
        long elapsed = System.currentTimeMillis() - started;

        assertThat(result.stopped()).isTrue();
        assertThat(result.steps().get(0).messageKey()).isEqualTo("engine.run.stopped");
        assertThat(result.steps().get(0).attempts()).isEqualTo(1);
        assertThat(elapsed).isLessThan(1500);
    }

    /** Records the context of every call; fails the first {@code failures} calls, then succeeds. */
    private static StepType contextRecording(String name, boolean retryable, int failures, List<StepContext> seen) {
        AtomicInteger calls = new AtomicInteger();
        return new StepType() {
            public String name() { return name; }
            public boolean retryable() { return retryable; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                throw new AssertionError("the engine must call the three-argument execute");
            }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested, StepContext context) {
                seen.add(context);
                return calls.getAndIncrement() < failures
                        ? StepOutcome.failure("not yet")
                        : StepOutcome.success("ok");
            }
        };
    }

    @Test
    @DisplayName("Should give every step, retry and cleanup entry the same scenario start, and the next scenario a new one")
    void testStepContextCarriesScenarioStart() throws InterruptedException {
        List<StepContext> seen = new ArrayList<>();
        ScenarioEngine engine = engineWith(
                contextRecording("action", false, 0, seen),
                contextRecording("check", true, 2, seen),
                contextRecording("undo", false, 0, seen));
        Scenario scenario = withCleanup(List.of(
                        new StepSpec("action", Map.of("dn", "x")),
                        new StepSpec("check", Map.of("dn", "x", "wait", Boolean.TRUE))),
                new StepSpec("undo", Map.of("dn", "x")));

        Instant before = Instant.now();
        ScenarioResult first = engine.run(scenario, "t.yaml");
        Instant after = Instant.now();

        assertThat(first.success()).isTrue();
        assertThat(seen).hasSize(5); // action, three attempts of check, undo
        Instant start = seen.get(0).scenarioStartedAt();
        assertThat(start).isBetween(before.minusMillis(1), after);
        assertThat(seen).extracting(StepContext::scenarioStartedAt).containsOnly(start);

        Thread.sleep(5);
        seen.clear();
        engine.run(scenario, "t.yaml");
        assertThat(seen).isNotEmpty();
        assertThat(seen.get(0).scenarioStartedAt()).isAfter(start);
    }

    @Test
    @DisplayName("Should still run a step type that implements only the two-argument execute")
    void testTwoArgumentStepStillRuns() {
        ScenarioEngine engine = engineWith(recordingAction("a"));

        ScenarioResult result = engine.run(withCleanup(List.of(new StepSpec("a", Map.of("dn", "step"))),
                new StepSpec("a", Map.of("dn", "cleanup"))), "t.yaml");

        assertThat(result.success()).isTrue();
        assertThat(events).containsExactly("run:a:step", "run:a:cleanup");
    }

    @Test
    @DisplayName("A step's memory lasts across its wait: attempts, and each step occurrence starts afresh (ITF-33)")
    void testStepMemorySurvivesWaitAttempts() {
        List<Integer> seen = new java.util.ArrayList<>();
        StepType counting = new StepType() {
            public String name() { return "count"; }
            public boolean retryable() { return true; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                throw new AssertionError("the engine calls the context overload");
            }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested,
                                       com.idm.test.engine.spi.StepContext context) {
                int n = context.memory().increment("n");
                seen.add(n);
                return n < 3 ? StepOutcome.failure("not yet") : StepOutcome.success("third time");
            }
        };
        ScenarioEngine engine = engineWith(counting);

        ScenarioResult result = engine.run(scenario(
                new StepSpec("count", Map.of("wait", Map.of("timeout", "5s", "poll", "1s"))),
                new StepSpec("count", Map.of("wait", Map.of("timeout", "5s", "poll", "1s")))), "t.yaml");

        assertThat(result.success()).as(result.failureSummary()).isTrue();
        assertThat(seen).containsExactly(1, 2, 3, 1, 2, 3);
    }

    /** Echoes its 'newValue' as its message, evidence and value; fails until its third call. */
    private static StepType echo() {
        AtomicInteger calls = new AtomicInteger();
        return new StepType() {
            public String name() { return "echo"; }
            public boolean retryable() { return true; }
            public java.util.Set<String> acceptedParams() { return java.util.Set.of("newValue", "note", "password", "clientSecret", "wait"); }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                String text = "sent " + params.getOrDefault("newValue", params.get("note"));
                StepOutcome outcome = calls.incrementAndGet() < 2 ? StepOutcome.failure(text) : StepOutcome.success(text, text);
                return outcome.withEvidence(new com.idm.test.engine.spi.CommandEvidence("echo", List.of(text), 0, 1L,
                        false, text, null, null, null, null));
            }
        };
    }

    @Test
    @DisplayName("A generated password is masked by value under any key: message, params, evidence, waits, listener (ITF-33)")
    void testGeneratedPasswordMaskedUnderAnyKey() {
        List<String> heard = new java.util.ArrayList<>();
        com.idm.test.engine.spi.RunListener listener = new com.idm.test.engine.spi.RunListener() {
            public void stepStarted(int index, String type, String description) { heard.add(String.valueOf(description)); }
            public void attempt(int index, int attempt, long elapsedMillis, String message) { heard.add(message); }
            public void stepFinished(StepResult result) { heard.add(String.valueOf(result)); }
        };
        ScenarioEngine engine = engineWith(echo());

        ScenarioResult result = engine.run(new Scenario("Test", null,
                Map.of("user", new FixtureSpec("random-user", Map.of())),
                List.of(new StepSpec("echo", Map.of(
                        "newValue", "{\"pw\":\"${user.password}\"}",
                        "description", "sending ${user.password}",
                        "wait", Map.of("timeout", "5s", "poll", "1s")))),
                List.of()), "t.yaml", listener, () -> false);

        String password = engine.secretValues().values().stream().filter(v -> v.length() == 16).findFirst().orElseThrow();
        assertThat(result.success()).as(result.failureSummary()).isTrue();
        assertThat(String.valueOf(result)).doesNotContain(password).contains("****");
        assertThat(heard).isNotEmpty().allSatisfy(text -> assertThat(text).doesNotContain(password));
    }

    @Test
    @DisplayName("A value written under a secret-looking key is masked wherever it shows later (ITF-33)")
    void testResolvedSecretKeyValueMaskedElsewhere() {
        ScenarioEngine engine = engineWith(echo());

        ScenarioResult result = engine.run(scenario(
                new StepSpec("echo", Map.of("password", "Lit3ral-Value", "note", "first")),
                new StepSpec("echo", Map.of("note", "Lit3ral-Value"))), "t.yaml");

        assertThat(String.valueOf(result.steps())).doesNotContain("Lit3ral-Value");
    }

    @Test
    @DisplayName("Only keys that end with a secret word are masked by value: passwordRequired: TRUE is not (ITF-33, ITF-104)")
    void testOnlyPasswordKeysMaskedByValue() {
        ScenarioEngine engine = engineWith(echo());

        ScenarioResult result = engine.run(scenario(
                new StepSpec("echo", Map.of("passwordRequired", "TRUE", "note", "TRUE"))), "t.yaml");

        assertThat(engine.secretValues().values()).doesNotContain("TRUE");
        assertThat(result.steps().get(0).message()).isEqualTo("sent TRUE");
    }

    @Test
    @DisplayName("A set: value under a key that ends with a secret word is masked by value (ITF-104)")
    void testSecretLookingSetKeyMaskedByValue() {
        ScenarioEngine engine = engineWith(echo());

        ScenarioResult result = engine.run(scenario(
                new StepSpec("set", Map.of("apiToken", "Tok-12345678")),
                new StepSpec("echo", Map.of("note", "${apiToken}"))), "t.yaml");

        assertThat(engine.secretValues().values()).contains("Tok-12345678");
        assertThat(result.steps().get(1).message()).isEqualTo("sent ****");
    }

    @Test
    @DisplayName("A number under a secret key is masked by its text, unless shorter than four characters (ITF-104)")
    void testNumberUnderSecretKeyMaskedByValue() {
        ScenarioEngine engine = engineWith(echo());

        engine.run(scenario(
                new StepSpec("set", Map.of("apiToken", 98765432, "pin", Map.of("secret", 123)))), "t.yaml");

        assertThat(engine.secretValues().values()).contains("98765432").doesNotContain("123");
    }

    @Test
    @DisplayName("A literal step parameter under a key that ends with a secret word is masked by value (ITF-104)")
    void testLiteralSecretLookingParamMaskedByValue() {
        ScenarioEngine engine = engineWith(echo());

        ScenarioResult result = engine.run(scenario(
                new StepSpec("echo", Map.of("clientSecret", "Cs-abcdef", "note", "Cs-abcdef"))), "t.yaml");

        assertThat(result.steps().get(0).message()).isEqualTo("sent ****");
    }

    /** Runs a step that captures {@code value} under the neutral name {@code login}; returns the engine. */
    private ScenarioEngine captured(Object value, StepSpec... after) {
        ScenarioEngine engine = engineWith(valueProducing("probe", value), echo());
        List<StepSpec> steps = new ArrayList<>();
        steps.add(new StepSpec("probe", Map.of("dn", "x", "as", "login")));
        steps.addAll(List.of(after));
        engine.run(scenario(steps.toArray(StepSpec[]::new)), "t.yaml");
        return engine;
    }

    @Test
    @DisplayName("A token inside a captured response is masked by value, tokenType beside it is not (ITF-104)")
    void testCapturedBodyTokenMaskedByValue() {
        ScenarioEngine engine = engineWith(valueProducing("probe", Map.of("status", 200,
                "body", Map.of("access_token", "Tok-abcdef12", "token_type", "Bearer"))), echo());

        ScenarioResult result = engine.run(scenario(
                new StepSpec("probe", Map.of("dn", "x", "as", "login")),
                new StepSpec("echo", Map.of("note", "Tok-abcdef12 Bearer"))), "t.yaml");

        assertThat(result.steps().get(1).message()).isEqualTo("sent **** Bearer");
    }

    @Test
    @DisplayName("eDirectory flags in a captured entry are not masked by value (ITF-104)")
    void testCapturedLdapFlagsNotMasked() {
        ScenarioEngine engine = captured(Map.of("dn", "cn=x", "passwordRequired", "TRUE",
                "pwdChangedTime", "20261216000000Z"));

        assertThat(engine.secretValues().values()).doesNotContain("TRUE", "20261216000000Z");
    }

    @Test
    @DisplayName("A PASSWORD column in captured rows is masked by value (ITF-104)")
    void testCapturedRowsPasswordColumnMasked() {
        ScenarioEngine engine = captured(List.of(Map.of("ID", 1, "PASSWORD", "Row-Pass-1")));

        assertThat(engine.secretValues().values()).contains("Row-Pass-1");
    }

    @Test
    @DisplayName("Every value of a captured Set-Cookie header list is masked by value (ITF-104)")
    void testCapturedHeaderListMasked() {
        ScenarioEngine engine = captured(Map.of("headers",
                Map.of("Set-Cookie", List.of("sid=abc12345", "csrf=xyz98765"))));

        assertThat(engine.secretValues().values()).contains("sid=abc12345", "csrf=xyz98765");
    }

    @Test
    @DisplayName("true or false under a secret key is never masked by value: a CORS credentials header keeps true readable (ITF-104 review)")
    void testBooleanTextNeverMaskedByValue() {
        ScenarioEngine engine = captured(Map.of("headers",
                Map.of("Access-Control-Allow-Credentials", List.of("true"))),
                new StepSpec("set", Map.of("clientSecret", "FALSE")),
                new StepSpec("echo", Map.of("clientSecret", "False", "note", "x")));

        assertThat(engine.secretValues().values()).doesNotContain("true", "FALSE", "False");
    }

    @Test
    @DisplayName("A plain value captured under a neutral name is not masked (ITF-104)")
    void testCapturedNeutralScalarNotMasked() {
        ScenarioEngine engine = captured("plain-value");

        assertThat(engine.secretValues().values()).doesNotContain("plain-value");
    }

    @Test
    @DisplayName("A password generated to rules is a secret value of the run (ITF-78)")
    void testGeneratedPasswordToRulesIsSecret() {
        ScenarioEngine engine = engineWith(echo());

        engine.run(new Scenario("Test", null,
                Map.of("user", new FixtureSpec("random-user", Map.of(), Map.of("length", 10))),
                List.of(new StepSpec("echo", Map.of("note", "x", "wait", Map.of("timeout", "5s", "poll", "1s")))),
                List.of()), "t.yaml", null, () -> false);

        assertThat(engine.secretValues().values()).anySatisfy(value -> assertThat(value).hasSize(10));
    }
}
