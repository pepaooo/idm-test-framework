package com.idm.test.engine;

import com.idm.test.core.engine.TestExecutor;
import com.idm.test.engine.expr.EncryptionKeys;
import com.idm.test.engine.expr.ExpressionEvaluator;
import com.idm.test.engine.functions.FunctionEnvironment;
import com.idm.test.engine.functions.FunctionLibrary;
import com.idm.test.engine.functions.FunctionSource;
import com.idm.test.engine.functions.JavaClassList;
import com.idm.test.engine.functions.TestJars;
import com.idm.test.engine.functions.testjar.Counter;
import com.idm.test.engine.model.Scenario;
import com.idm.test.engine.model.StepSpec;
import com.idm.test.engine.result.CleanupResult;
import com.idm.test.engine.result.CleanupStatus;
import com.idm.test.engine.result.ScenarioResult;
import com.idm.test.engine.result.SecretValues;
import com.idm.test.engine.result.Secrets;
import com.idm.test.engine.result.StepResult;
import com.idm.test.engine.spi.DeferredExpression;
import com.idm.test.engine.spi.FunctionApproval;
import com.idm.test.engine.spi.FunctionEvidence;
import com.idm.test.engine.spi.JsonMappers;
import com.idm.test.engine.spi.RunListener;
import com.idm.test.engine.spi.StepOutcome;
import com.idm.test.engine.spi.StepType;
import com.idm.test.engine.steps.FunctionCallStep;
import com.idm.test.utils.data.TestDataGenerator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Library functions called from {@code js:{ }} in action fields (ITF-97): each call crosses the trust boundary
 * once, with plain data, and is recorded under its step; assertions, deferred checks and descriptions never
 * reach Java.
 */
@DisplayName("ScenarioEngine: library functions in action fields")
class ScenarioEngineFunctionsTest {

    private static final String LIBRARY = """
            function nextId() {
              return String(Packages.com.idm.test.engine.functions.testjar.Counter.next(settings.counterFile));
            }
            function upper(text) { return text.toUpperCase(); }
            function takes(callback) { return 'took'; }
            function boom() {
              throw new Error('boom');
            }
            function secretEcho(password) { return 'ok'; }
            function genPassword() { return 'Gen-' + 'S3cretXyz'; }
            function genLogged() { var p = 'Gen-' + 'L0ggedXyz'; console.log('made ' + p); return p; }
            function reject(value) { throw new Error('rejected ' + value); }
            """;

    @TempDir
    Path folder;

    private Path counterFile;
    private URLClassLoader jars;
    private final List<Map<String, Object>> actions = new ArrayList<>();

    @AfterEach
    void closeJars() throws Exception {
        if (jars != null) {
            jars.close();
        }
    }

    /** An action: records the parameters it ran with. Not retryable. */
    private StepType action() {
        return new StepType() {
            public String name() { return "test.action"; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                actions.add(params);
                return StepOutcome.success("ran");
            }
        };
    }

    /** An assertion: retryable, passes at once. */
    private StepType check() {
        return new StepType() {
            public String name() { return "test.check"; }
            public boolean retryable() { return true; }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                actions.add(params);
                return StepOutcome.success("checked");
            }
        };
    }

    /** An action whose {@code expect:} is deferred: it evaluates it itself, as a waiting check does. */
    private StepType deferred() {
        return new StepType() {
            public String name() { return "test.deferred"; }
            public Set<String> deferredParams() { return Set.of("expect"); }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
                actions.add(params);
                Object value = ((DeferredExpression) params.get("expect")).evaluate(Map.of());
                return StepOutcome.success("evaluated " + value);
            }
        };
    }

    private ScenarioEngine engine(FunctionApproval approval) throws Exception {
        counterFile = folder.resolve("calls.txt");
        Path jar = TestJars.jarOf(folder, "counter.jar", Counter.class);
        jars = new URLClassLoader(new URL[]{jar.toUri().toURL()}, ClassLoader.getPlatformClassLoader());
        FunctionLibrary library = FunctionLibrary.load(
                List.of(new FunctionSource("ids.js", LIBRARY.getBytes(StandardCharsets.UTF_8))));
        FunctionEnvironment environment = new FunctionEnvironment(library,
                JavaClassList.of(JavaClassList.DEFAULT_PATTERNS), jars, Map.of("counterFile", counterFile.toString()),
                Duration.ofSeconds(10), "test-library", approval, "run-1");
        SecretValues secrets = new SecretValues();
        EncryptionKeys keys = EncryptionKeys.of(Map.of("k",
                EncryptionKeys.key(Base64.getEncoder().encodeToString(new byte[16]), null, null)));
        Map<String, StepType> registry = new LinkedHashMap<>();
        registry.put("test.action", action());
        registry.put("test.check", check());
        registry.put("test.deferred", deferred());
        registry.put(FunctionCallStep.NAME, new FunctionCallStep(environment));
        return new ScenarioEngine(registry, new FixtureFactory(new TestDataGenerator()), new TestExecutor(),
                Duration.ofSeconds(2), Duration.ofMillis(50), new ExpressionEvaluator(keys, secrets, library), secrets,
                environment);
    }

    private ScenarioEngine approvedEngine() throws Exception {
        return engine(hash -> true);
    }

    private static Scenario scenario(StepSpec... steps) {
        return new Scenario("Functions", null, Map.of(), List.of(steps));
    }

    private static Map<String, Object> params(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    private long calls() throws Exception {
        return Files.exists(counterFile) ? Files.readAllLines(counterFile).size() : 0;
    }

    @Test
    @DisplayName("A set: value calls a Java function once and records it under the field")
    void setValueCallsJavaFunctionOnce() throws Exception {
        ScenarioResult result = approvedEngine().run(scenario(
                new StepSpec("set", params("employeeId", "js:{ nextId() }")),
                new StepSpec("test.action", params("dn", "${employeeId}"))), "f.yaml");

        assertThat(result.success()).as(result.steps().toString()).isTrue();
        StepResult set = result.steps().get(0);
        assertThat(set.resolvedParams()).containsEntry("employeeId", "E1");
        assertThat(set.functionCalls()).hasSize(1);
        FunctionEvidence call = set.functionCalls().get(0);
        assertThat(call.field()).isEqualTo("set: employeeId");
        assertThat(call.expression()).isEqualTo("js:{ nextId() }");
        assertThat(call.function()).isEqualTo("nextId");
        assertThat(call.file()).isEqualTo("ids.js");
        assertThat(call.result()).isEqualTo("E1");
        assertThat(call.error()).isNull();
        assertThat(call.libraryHash()).isEqualTo("test-library");
        assertThat(actions).singleElement().satisfies(params -> assertThat(params).containsEntry("dn", "E1"));
        assertThat(calls()).isEqualTo(1);
    }

    @Test
    @DisplayName("An action field calls a Java function once, before the action runs")
    void actionFieldCallsOnce() throws Exception {
        ScenarioResult result = approvedEngine().run(scenario(
                new StepSpec("test.action", params("dn", "js:{ 'cn=' + nextId() }"))), "f.yaml");

        assertThat(result.success()).as(result.steps().toString()).isTrue();
        StepResult step = result.steps().get(0);
        assertThat(step.resolvedParams()).containsEntry("dn", "cn=E1");
        assertThat(step.functionCalls()).singleElement().satisfies(call -> {
            assertThat(call.field()).isEqualTo("dn");
            assertThat(call.expression()).isEqualTo("js:{ 'cn=' + nextId() }");
            assertThat(call.result()).isEqualTo("E1");
        });
        assertThat(actions).singleElement().satisfies(params -> assertThat(params).containsEntry("dn", "cn=E1"));
        assertThat(calls()).isEqualTo(1);
    }

    @Test
    @DisplayName("Nested fields are named by path; arguments are masked by parameter name")
    void nestedFieldPaths() throws Exception {
        ScenarioResult result = approvedEngine().run(scenario(
                new StepSpec("test.action", params(
                        "attributes", params("mail", "js:{ upper('a') }"),
                        "args", List.of("a", "b", "js:{ secretEcho('hunter2') }")))), "f.yaml");

        assertThat(result.success()).as(result.steps().toString()).isTrue();
        List<FunctionEvidence> calls = result.steps().get(0).functionCalls();
        assertThat(calls).extracting(FunctionEvidence::field).containsExactly("attributes.mail", "args[2]");
        assertThat(calls.get(0).args()).containsExactly("a");
        assertThat(calls.get(1).args()).containsExactly("***");
    }

    @Test
    @DisplayName("An assertion's field is pure: a Java function there is refused and never runs")
    void assertionFieldRefused() throws Exception {
        ScenarioResult result = approvedEngine().run(scenario(
                new StepSpec("test.check", params("dn", "js:{ nextId() }"))), "f.yaml");

        assertThat(result.success()).isFalse();
        StepResult step = result.steps().get(0);
        assertThat(step.message()).contains("`nextId` uses Java, which an assertion cannot call");
        assertThat(step.functionCalls()).isEmpty();
        assertThat(actions).isEmpty();
        assertThat(calls()).isZero();
    }

    @Test
    @DisplayName("A deferred parameter is pure: a Java function there is refused and never runs")
    void deferredParamRefused() throws Exception {
        ScenarioResult result = approvedEngine().run(scenario(
                new StepSpec("test.deferred", params("expect", "js:{ nextId() }"))), "f.yaml");

        assertThat(result.success()).isFalse();
        assertThat(result.steps().get(0).message()).contains("`nextId` uses Java, which an assertion cannot call");
        assertThat(result.steps().get(0).functionCalls()).isEmpty();
        assertThat(calls()).isZero();
    }

    @Test
    @DisplayName("A description is pure: one that needs Java fails its step, naming description, and never runs it")
    void descriptionNeverCallsJava() throws Exception {
        String written = "js:{ 'made ' + nextId() }";
        ScenarioResult result = approvedEngine().run(scenario(
                new StepSpec("test.action", params("description", written, "dn", "x"))), "f.yaml");

        assertThat(result.success()).isFalse();
        StepResult step = result.steps().get(0);
        assertThat(step.success()).isFalse();
        assertThat(step.description()).isEqualTo(written);
        assertThat(step.message()).startsWith("could not resolve 'description': ")
                .contains("`nextId` uses Java, which an assertion cannot call");
        assertThat(step.functionCalls()).isEmpty();
        assertThat(actions).isEmpty();
        assertThat(calls()).isZero();
    }

    @Test
    @DisplayName("A cleanup entry's field calls a Java function once and records it on the cleanup result")
    void cleanupFieldCallsOnce() throws Exception {
        ScenarioResult result = approvedEngine().run(new Scenario("Functions", null, Map.of(), List.of(),
                List.of(new StepSpec("test.action", params("dn", "js:{ 'cn=' + nextId() }")))), "f.yaml");

        assertThat(result.success()).as(result.cleanup().toString()).isTrue();
        CleanupResult entry = result.cleanup().get(0);
        assertThat(entry.status()).isEqualTo(CleanupStatus.SUCCEEDED);
        assertThat(entry.functionCalls()).singleElement().satisfies(call -> {
            assertThat(call.field()).isEqualTo("dn");
            assertThat(call.expression()).isEqualTo("js:{ 'cn=' + nextId() }");
            assertThat(call.result()).isEqualTo("E1");
        });
        assertThat(actions).singleElement().satisfies(params -> assertThat(params).containsEntry("dn", "cn=E1"));
        assertThat(calls()).isEqualTo(1);
    }

    @Test
    @DisplayName("A cleanup entry with an unapproved library keeps pure functions and refuses Java ones")
    void cleanupUnapprovedFallsBackToPure() throws Exception {
        ScenarioResult result = engine(FunctionApproval.NONE).run(new Scenario("Functions", null, Map.of(), List.of(),
                List.of(new StepSpec("test.action", params("dn", "js:{ upper('a') }")),
                        new StepSpec("test.action", params("dn", "js:{ nextId() }")))), "f.yaml");

        assertThat(result.cleanup().get(0).status()).isEqualTo(CleanupStatus.SUCCEEDED);
        assertThat(result.cleanup().get(0).functionCalls()).isEmpty();
        assertThat(result.cleanup().get(1).status()).isEqualTo(CleanupStatus.FAILED);
        assertThat(result.cleanup().get(1).message())
                .contains("`nextId` uses Java; the function library is not approved on this machine");
        assertThat(actions).singleElement().satisfies(params -> assertThat(params).containsEntry("dn", "A"));
        assertThat(calls()).isZero();
    }

    @Test
    @DisplayName("A failed field call in cleanup fails the entry before it runs, with the call recorded")
    void cleanupFailedFieldRecorded() throws Exception {
        ScenarioResult result = approvedEngine().run(new Scenario("Functions", null, Map.of(), List.of(),
                List.of(new StepSpec("test.action", params("dn", "js:{ boom() }")))), "f.yaml");

        CleanupResult entry = result.cleanup().get(0);
        assertThat(entry.status()).isEqualTo(CleanupStatus.FAILED);
        assertThat(entry.message()).contains("dn").contains("boom");
        assertThat(entry.functionCalls()).singleElement().satisfies(call -> assertThat(call.error()).contains("boom"));
        assertThat(actions).isEmpty();
    }

    @Test
    @DisplayName("An unapproved library keeps pure functions working and refuses Java ones")
    void unapprovedFallsBackToPure() throws Exception {
        ScenarioEngine engine = engine(FunctionApproval.NONE);

        ScenarioResult pure = engine.run(scenario(
                new StepSpec("set", params("name", "js:{ upper('ann') }"))), "f.yaml");
        ScenarioResult java = engine.run(scenario(
                new StepSpec("set", params("employeeId", "js:{ nextId() }"))), "f.yaml");

        assertThat(pure.success()).as(pure.steps().toString()).isTrue();
        assertThat(pure.steps().get(0).resolvedParams()).containsEntry("name", "ANN");
        assertThat(pure.steps().get(0).functionCalls()).isEmpty();
        assertThat(java.success()).isFalse();
        assertThat(java.steps().get(0).message())
                .contains("`nextId` uses Java; the function library is not approved on this machine");
        assertThat(calls()).isZero();
    }

    @Test
    @Timeout(20)
    @DisplayName("An expression in an action field keeps its instruction budget")
    void expressionWithoutLibraryKeepsBudget() throws Exception {
        ScenarioResult result = approvedEngine().run(scenario(
                new StepSpec("test.action", params("dn", "js:{ while(true){} }"))), "f.yaml");

        assertThat(result.success()).isFalse();
        assertThat(result.steps().get(0).message()).contains("expression ran too long and was stopped")
                .doesNotContain("timed out");
        assertThat(actions).isEmpty();
    }

    @Test
    @DisplayName("List helpers and encrypt work beside a bridged call")
    void helpersStillWorkBesideBridges() throws Exception {
        ScenarioResult result = approvedEngine().run(scenario(
                new StepSpec("set", params("list", List.of("E1", "E9"))),
                new StepSpec("test.action", params("dn", "js:{ containsAll(list, [nextId()]) }")),
                new StepSpec("test.action", params("dn", "js:{ encrypt('k', nextId()) }")),
                new StepSpec("test.action", params("dn", "js:{ upper.call(null, 'a') }"))), "f.yaml");

        assertThat(result.success()).as(result.steps().toString()).isTrue();
        assertThat(actions.get(0)).containsEntry("dn", true);
        assertThat(actions.get(1).get("dn")).isInstanceOf(String.class).isNotEqualTo("E2");
        assertThat(Base64.getDecoder().decode((String) actions.get(1).get("dn"))).isNotEmpty();
        assertThat(actions.get(2)).containsEntry("dn", "A");
        assertThat(calls()).isEqualTo(2);
    }

    @Test
    @DisplayName("The expression itself reaches neither settings nor Java, and cannot pass a callback")
    void expressionCannotReachSettingsOrJava() throws Exception {
        ScenarioEngine engine = approvedEngine();

        ScenarioResult settings = engine.run(scenario(
                new StepSpec("test.action", params("dn", "js:{ settings.counterFile }"))), "f.yaml");
        ScenarioResult java = engine.run(scenario(
                new StepSpec("test.action", params("dn", "js:{ String(java.time.LocalDate.now()) }"))), "f.yaml");
        ScenarioResult callback = engine.run(scenario(
                new StepSpec("test.action", params("dn", "js:{ takes(function () { return 1; }) }"))), "f.yaml");

        assertThat(settings.success()).isFalse();
        assertThat(settings.steps().get(0).message()).contains("\"settings\" is not defined");
        assertThat(java.success()).isFalse();
        assertThat(callback.success()).isFalse();
        assertThat(callback.steps().get(0).message())
                .contains("Argument 1 of `takes` is a JavaScript function");
        assertThat(actions).isEmpty();
    }

    @Test
    @DisplayName("A failed field call stops the step before its action, naming the field")
    void failedFieldStopsBeforeAction() throws Exception {
        ScenarioResult result = approvedEngine().run(scenario(
                new StepSpec("test.action", params("dn", "x", "attributes", params("cn", "js:{ boom() }")))),
                "f.yaml");

        assertThat(result.success()).isFalse();
        StepResult step = result.steps().get(0);
        assertThat(step.message()).contains("attributes.cn").contains("boom");
        assertThat(step.functionCalls()).singleElement().satisfies(call -> {
            assertThat(call.field()).isEqualTo("attributes.cn");
            assertThat(call.error()).contains("boom");
            assertThat(call.location()).contains("ids.js");
        });
        assertThat(actions).isEmpty();
    }

    @Test
    @DisplayName("results.json leaves out functionCalls when there are none")
    void resultsJsonOmitsEmptyFunctionCalls() throws Exception {
        ScenarioResult result = approvedEngine().run(scenario(
                new StepSpec("test.action", params("dn", "plain")),
                new StepSpec("test.action", params("dn", "js:{ upper('x') }"))), "f.yaml");

        var json = JsonMappers.builder().build();
        assertThat(json.writeValueAsString(result.steps().get(0))).doesNotContain("functionCalls");
        assertThat(json.writeValueAsString(result.steps().get(1))).contains("\"functionCalls\"")
                .contains("\"field\":\"dn\"");
        assertThat(json.writeValueAsString(new CleanupResult(0, "test.action", Map.of(), CleanupStatus.SUCCEEDED, 1,
                "ok"))).doesNotContain("functionCalls");
    }

    @Test
    @DisplayName("A call for a secret-named field shows *** for its expression and result; the value is masked")
    void secretFieldCallMasked() throws Exception {
        ScenarioResult result = approvedEngine().run(scenario(
                new StepSpec("test.action", params("dn", "x", "password", "js:{ genPassword() }"))), "f.yaml");

        assertThat(result.success()).as(result.steps().toString()).isTrue();
        assertThat(actions.get(0)).containsEntry("password", "Gen-S3cretXyz");
        assertThat(result.steps().get(0).functionCalls()).singleElement().satisfies(call -> {
            assertThat(call.field()).isEqualTo("password");
            assertThat(call.expression()).isEqualTo("***");
            assertThat(call.result()).isEqualTo("***");
        });
        assertThat(JsonMappers.builder().build().writeValueAsString(result)).doesNotContain("S3cretXyz");
    }

    @Test
    @DisplayName("When a later field fails, an earlier secret-named field call's result is still masked")
    void secretFromEarlierFieldMaskedOnFailure() throws Exception {
        ScenarioResult result = approvedEngine().run(scenario(
                new StepSpec("test.action", params("password", "js:{ genPassword() }",
                        "dn", "js:{ reject(genPassword()) }"))), "f.yaml");

        assertThat(result.success()).isFalse();
        StepResult step = result.steps().get(0);
        assertThat(step.functionCalls()).hasSize(3);
        assertThat(step.message()).contains("rejected").doesNotContain("S3cretXyz");
        assertThat(JsonMappers.builder().build().writeValueAsString(result)).doesNotContain("S3cretXyz");
        assertThat(actions).isEmpty();
    }

    @Test
    @DisplayName("A cleanup call for a secret-named field is masked too")
    void cleanupSecretFieldMasked() throws Exception {
        ScenarioResult result = approvedEngine().run(new Scenario("Functions", null, Map.of(), List.of(),
                List.of(new StepSpec("test.action", params("attributes", params("userPassword",
                        "js:{ genPassword() }"))))), "f.yaml");

        assertThat(result.cleanup().get(0).functionCalls()).singleElement().satisfies(call -> {
            assertThat(call.field()).isEqualTo("attributes.userPassword");
            assertThat(call.result()).isEqualTo("***");
            assertThat(call.expression()).isEqualTo("***");
        });
        assertThat(JsonMappers.builder().build().writeValueAsString(result)).doesNotContain("S3cretXyz");
    }

    @Test
    @DisplayName("function.call captured under a secret-looking as: name is masked like a set: value")
    void functionCallCapturedAsSecretMasked() throws Exception {
        List<StepResult> reported = new ArrayList<>();
        ScenarioEngine engine = approvedEngine();
        ScenarioResult result = engine.run(scenario(
                new StepSpec("function.call", params("function", "genPassword", "as", "password")),
                new StepSpec("test.action", params("dn", "x", "note", "${password}"))), "f.yaml",
                new RunListener() {
                    @Override
                    public void stepFinished(StepResult step) {
                        reported.add(step);
                    }
                }, () -> false);

        assertThat(result.success()).as(result.steps().toString()).isTrue();
        assertThat(actions.get(0)).containsEntry("note", "Gen-S3cretXyz");
        assertThat(result.steps().get(0).evidence()).isInstanceOfSatisfying(FunctionEvidence.class,
                call -> assertThat(call.result()).isEqualTo("***"));
        assertThat(JsonMappers.builder().build().writeValueAsString(result)).doesNotContain("S3cretXyz");
        assertThat(JsonMappers.builder().build().writeValueAsString(reported)).doesNotContain("S3cretXyz");
        assertThat(engine.secretValues().mask("Gen-S3cretXyz")).doesNotContain("S3cretXyz");
    }

    @Test
    @DisplayName("A function's console.log of the secret it returns is masked in evidence, results, report and events (ITF-104)")
    void functionCallLoggedSecretMasked() throws Exception {
        List<Object> events = new ArrayList<>();
        ScenarioResult result = approvedEngine().run(scenario(
                new StepSpec("function.call", params("function", "genLogged", "as", "password"))), "f.yaml",
                new RunListener() {
                    @Override
                    public void stepStarted(int index, String type, String description) {
                        events.add(String.valueOf(description));
                    }

                    @Override
                    public void attempt(int index, int attempt, long elapsedMillis, String message) {
                        events.add(String.valueOf(message));
                    }

                    @Override
                    public void stepFinished(StepResult step) {
                        events.add(step);
                    }
                }, () -> false);

        assertThat(result.success()).as(result.steps().toString()).isTrue();
        assertThat(result.steps().get(0).evidence()).isInstanceOfSatisfying(FunctionEvidence.class,
                call -> assertThat(call.log()).contains("made ****").doesNotContain("L0ggedXyz"));
        assertThat(result.steps().get(0).message()).doesNotContain("L0ggedXyz");
        assertThat(JsonMappers.builder().build().writeValueAsString(result)).doesNotContain("L0ggedXyz");
        assertThat(JsonMappers.builder().build().writeValueAsString(events)).doesNotContain("L0ggedXyz");
        Path report = folder.resolve("report.html");
        com.idm.test.engine.result.HtmlReportWriter.write(
                com.idm.test.engine.result.RunInfo.minimal("test"), List.of(result), report);
        assertThat(Files.readString(report)).doesNotContain("L0ggedXyz");
    }

    @Test
    @DisplayName("function.call captured under an ordinary as: name shows its result")
    void functionCallCapturedPlainShown() throws Exception {
        ScenarioResult result = approvedEngine().run(scenario(
                new StepSpec("function.call", params("function", "upper", "args", List.of("abc"), "as", "name"))),
                "f.yaml");

        assertThat(result.success()).as(result.steps().toString()).isTrue();
        assertThat(result.steps().get(0).evidence()).isInstanceOfSatisfying(FunctionEvidence.class,
                call -> assertThat(call.result()).isEqualTo("ABC"));
    }

    @Test
    @DisplayName("Secrets.paramsMasked masks a field call made for a secret-named field")
    void paramsMaskedMasksSecretFieldCalls() {
        FunctionEvidence raw = new FunctionEvidence("genPassword", "ids.js", "set: userPassword",
                "js:{ genPassword() }", List.of("seed"), "Gen-S3cretXyz", "", 1, false, null, null, "h");
        StepResult step = new StepResult(0, "set", Map.of(), true, 1, "ok", null, null, null, null, null, null, null,
                null, null, null, List.of(raw));

        FunctionEvidence masked = Secrets.paramsMasked(step).functionCalls().get(0);

        assertThat(masked.result()).isEqualTo("***");
        assertThat(masked.expression()).isEqualTo("***");
        assertThat(masked.args()).containsExactly("***");
    }
}
