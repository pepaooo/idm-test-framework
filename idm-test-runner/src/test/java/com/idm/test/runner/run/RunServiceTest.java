package com.idm.test.runner.run;

import com.idm.test.engine.result.CleanupResult;
import com.idm.test.engine.result.ScenarioResult;
import com.idm.test.engine.result.StepResult;
import com.idm.test.engine.spi.Message;
import com.idm.test.runner.ExitCodes;
import com.idm.test.runner.LabFixture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.idm.test.runner.LabFixture.BAD_STEP;
import static com.idm.test.runner.LabFixture.DB_PASSWORD;
import static com.idm.test.runner.LabFixture.LDAP_PASSWORD;
import static com.idm.test.runner.LabFixture.REST_PASSWORD;
import static com.idm.test.runner.LabFixture.WRONG_SN;
import static com.idm.test.runner.LabFixture.corpusScenario;
import static com.idm.test.runner.LabFixture.scenario;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The run service end to end, against the same embedded LDAP directory, file H2 database and
 * WireMock as {@code RunCommandTest}: what a listener hears, in order, and that it hears no secret.
 */
@DisplayName("Run service")
class RunServiceTest {

    private static final String TENANT_SECRET = "Zq9xEventProbe";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-16T10:15:30Z"), ZoneOffset.UTC);
    private static final String RUN_ID = "20261016-101530-lab";

    private static LabFixture lab;

    @TempDir
    Path temp;

    @BeforeAll
    static void startSystems() throws Exception {
        lab = LabFixture.start();
        lab.wireMock().stubFor(get(urlEqualTo("/tenant-" + TENANT_SECRET + "/users")).willReturn(okJson("[]")));
    }

    @AfterAll
    static void stopSystems() {
        if (lab != null) {
            lab.close();
        }
    }

    // --- fixtures -----------------------------------------------------------------------------

    /** The lab's workspace, with the REST target {@code tenant} whose URL carries a secrets.env value. */
    private Path workspace() throws Exception {
        Path ws = lab.workspace(temp.resolve("ws"), LabFixture.database(temp.resolve("db")), null);
        lab.tenantTarget(ws, "IDM_TEST_TENANT_KEY");
        Files.writeString(ws.resolve("secrets.env"), "IDM_TEST_TENANT_KEY=" + TENANT_SECRET + "\n",
                StandardOpenOption.APPEND);
        return ws;
    }

    private static RunRequest request(Path ws) {
        return new RunRequest(ws, "lab", List.of(), Locale.ENGLISH, Map.of());
    }

    /** Every event as one line, and every text it carried, for the secret check. */
    private static final class Recorder implements RunEvents {

        final List<String> events = new ArrayList<>();
        final List<String> texts = new ArrayList<>();
        final List<ScenarioResult> finished = new ArrayList<>();
        RunOutcome outcome;
        Runnable onAttempt = () -> { };
        Runnable onScenarioFinished = () -> { };
        java.util.function.Consumer<StepResult> onStepFinished = step -> { };

        @Override
        public void runStarted(String runId, List<String> scenarios) {
            events.add("runStarted " + runId + " " + scenarios);
        }

        @Override
        public void scenarioStarted(String name) {
            events.add("scenarioStarted " + name);
        }

        @Override
        public void stepStarted(int index, String type, String description) {
            events.add("stepStarted " + index + " " + type);
            texts.add(description);
        }

        @Override
        public void attempt(int index, int attempt, long elapsedMillis, String message) {
            events.add("attempt " + index + " " + attempt);
            texts.add(message);
            onAttempt.run();
        }

        @Override
        public void stepFinished(StepResult result) {
            events.add("stepFinished " + result.index() + " " + result.type());
            texts.add(result.toString());
            onStepFinished.accept(result);
        }

        @Override
        public void cleanupFinished(CleanupResult result) {
            events.add("cleanupFinished " + result.index() + " " + result.type());
            texts.add(result.toString());
        }

        @Override
        public void scenarioFinished(ScenarioResult result) {
            events.add("scenarioFinished " + result.sourceName() + " " + result.success());
            texts.add(result.toString());
            finished.add(result);
            onScenarioFinished.run();
        }

        @Override
        public void runFinished(RunOutcome outcome) {
            events.add("runFinished");
            this.outcome = outcome;
        }

        @Override
        public void refused(Message reason) {
            events.add("refused " + reason.key());
            texts.add(reason.toString());
        }
    }

    // --- tests --------------------------------------------------------------------------------

    @Test
    @DisplayName("Should tell a listener the run, each scenario and step in order, and the counts at the end")
    void testEventsInOrder() throws Exception {
        Path ws = workspace();
        scenario(ws, "a-bad.yaml", BAD_STEP);
        corpusScenario(ws, "provisioning-user-to-ldap.yaml");
        scenario(ws, "wrong-sn.yaml", WRONG_SN);
        Recorder recorder = new Recorder();

        RunOutcome outcome = new RunService(CLOCK, false).run(request(ws), recorder, () -> false);

        assertThat(outcome.exitCode()).isEqualTo(ExitCodes.FAILED);
        assertThat(outcome.runId()).isEqualTo(RUN_ID);
        assertThat(outcome.folder()).isEqualTo(ws.toAbsolutePath().normalize().resolve("reports").resolve(RUN_ID));
        assertThat(outcome.total()).isEqualTo(3);
        assertThat(outcome.passed()).isEqualTo(1);
        assertThat(outcome.findings()).isEqualTo(1);
        assertThat(outcome.setupProblems()).isEqualTo(1);
        assertThat(outcome.stopped()).isFalse();
        assertThat(recorder.outcome).isEqualTo(outcome);
        assertThat(outcome.folder().resolve("results.json")).isRegularFile();

        List<String> events = recorder.events;
        assertThat(events.getFirst())
                .isEqualTo("runStarted " + RUN_ID + " [a-bad.yaml, provisioning-user-to-ldap.yaml, wrong-sn.yaml]");
        assertThat(events.getLast()).isEqualTo("runFinished");
        // A scenario that does not load never starts: it only finishes.
        assertThat(events.get(1)).isEqualTo("scenarioFinished a-bad.yaml false");
        assertThat(events).doesNotContain("scenarioStarted a-bad.yaml");
        assertThat(events).containsSubsequence(
                "scenarioStarted provisioning-user-to-ldap.yaml", "stepStarted 0 ldap.create",
                "stepFinished 0 ldap.create", "scenarioFinished provisioning-user-to-ldap.yaml true",
                "scenarioStarted wrong-sn.yaml", "stepStarted 0 ldap.create", "stepFinished 0 ldap.create",
                "stepStarted 1 ldap.verify", "attempt 1 1", "stepFinished 1 ldap.verify",
                "cleanupFinished 0 ldap.delete", "scenarioFinished wrong-sn.yaml false", "runFinished");
        assertThat(events).noneMatch(event -> event.startsWith("refused"));
        assertNoSecret(recorder);
    }

    @Test
    @DisplayName("Should deliver a guard refusal as refused, with no scenario events")
    void testGuardRefusal() throws Exception {
        Path ws = workspace();
        Files.writeString(ws.resolve("config/application-lab.yml"), """
                idm:
                  test:
                    ldap:
                      base-dn: dc=test,dc=com
                """);
        corpusScenario(ws, "provisioning-user-to-ldap.yaml");
        Recorder recorder = new Recorder();

        RunOutcome outcome = new RunService(CLOCK, false).run(request(ws), recorder, () -> false);

        assertThat(outcome.exitCode()).isEqualTo(ExitCodes.CANNOT_START);
        assertThat(outcome.total()).isZero();
        assertThat(recorder.events).hasSize(1);
        assertThat(recorder.events.getFirst()).startsWith("refused ");
        assertThat(recorder.outcome).isNull();
        assertNoSecret(recorder);
    }

    @Test
    @DisplayName("Should stop during a wait: the scenario is stopped and its cleanup is reported as skipped")
    void testStopDuringWait() throws Exception {
        Path ws = workspace();
        // First in order, so the stop comes during its wait.
        scenario(ws, "a-wrong-sn.yaml", WRONG_SN);
        corpusScenario(ws, "provisioning-user-to-ldap.yaml");
        Recorder recorder = new Recorder();
        AtomicBoolean stop = new AtomicBoolean();
        recorder.onAttempt = () -> stop.set(true);

        RunOutcome outcome = new RunService(CLOCK, false).run(request(ws), recorder, stop::get);

        assertThat(outcome.stopped()).isTrue();
        assertThat(outcome.exitCode()).isEqualTo(ExitCodes.FAILED);
        assertThat(outcome.total()).isEqualTo(2);
        assertThat(outcome.passed()).isZero();
        assertThat(outcome.findings()).isZero();
        assertThat(outcome.setupProblems()).isZero();
        assertThat(outcome.stoppedScenarios()).isEqualTo(1);
        assertThat(recorder.finished).hasSize(1);
        ScenarioResult stopped = recorder.finished.getFirst();
        assertThat(stopped.sourceName()).isEqualTo("a-wrong-sn.yaml");
        assertThat(stopped.stopped()).isTrue();
        assertThat(stopped.skippedCleanup()).extracting(CleanupResult::type).containsExactly("ldap.delete");
        assertThat(recorder.events).doesNotContain("cleanupFinished 0 ldap.delete")
                .doesNotContain("scenarioStarted provisioning-user-to-ldap.yaml");
        assertThat(recorder.events.getLast()).isEqualTo("runFinished");
    }

    @Test
    @DisplayName("Should mask every secrets.env value in what a listener hears, waiting history included")
    void testEventsAreMasked() throws Exception {
        Path ws = workspace();
        scenario(ws, "tenant-missing.yaml", """
                name: Tenant misses a path
                steps:
                  - rest.verify:
                      target: tenant
                      path: /missing
                      wait: true
                      expect:
                        status: 200
                """);
        scenario(ws, "tenant.yaml", """
                name: Tenant answers
                steps:
                  - rest.verify:
                      target: tenant
                      path: /users
                      expect:
                        status: 200
                """);
        Recorder recorder = new Recorder();

        RunOutcome outcome = new RunService(CLOCK, false).run(request(ws), recorder, () -> false);

        assertThat(outcome.passed()).as(recorder.events.toString()).isEqualTo(1);
        assertThat(outcome.findings()).isEqualTo(1);
        assertThat(recorder.events).contains("attempt 0 1");
        assertThat(String.join("\n", recorder.texts.stream().map(String::valueOf).toList())).contains("tenant-****");
        assertNoSecret(recorder);
    }

    @Test
    @DisplayName("Should keep every scenario in results.json and report.html when the listener throws at every event")
    void testThrowingListenerKeepsEveryResult() throws Exception {
        Path ws = workspace();
        scenario(ws, "a-bad.yaml", BAD_STEP);
        corpusScenario(ws, "provisioning-user-to-ldap.yaml");
        scenario(ws, "wrong-sn.yaml", WRONG_SN);
        RunEvents throwing = new RunEvents() {
            @Override
            public void runFolder(String runId) {
                throw new IllegalStateException("listener gone");
            }

            @Override
            public void runStarted(String runId, List<String> scenarios, Locale locale) {
                throw new IllegalStateException("listener gone");
            }

            @Override
            public void scenarioStarted(String name) {
                throw new IllegalStateException("listener gone");
            }

            @Override
            public void stepStarted(int index, String type, String description) {
                throw new IllegalStateException("listener gone");
            }

            @Override
            public void attempt(int index, int attempt, long elapsedMillis, String message) {
                throw new IllegalStateException("listener gone");
            }

            @Override
            public void stepFinished(StepResult result) {
                throw new IllegalStateException("listener gone");
            }

            @Override
            public void cleanupFinished(CleanupResult result) {
                throw new IllegalStateException("listener gone");
            }

            @Override
            public void scenarioFinished(ScenarioResult result, String failureLine) {
                throw new IllegalStateException("listener gone");
            }

            @Override
            public void runFinished(RunOutcome outcome) {
                throw new IllegalStateException("listener gone");
            }

            @Override
            public void refused(Message reason, String text, String stackTrace) {
                throw new IllegalStateException("listener gone");
            }

            @Override
            public void warning(Message warning, String text) {
                throw new IllegalStateException("listener gone");
            }
        };

        RunOutcome outcome = new RunService(CLOCK, false).run(request(ws), throwing, () -> false);

        assertThat(outcome.exitCode()).isEqualTo(ExitCodes.FAILED);
        assertThat(outcome.total()).isEqualTo(3);
        assertThat(outcome.passed()).isEqualTo(1);
        assertThat(outcome.findings()).isEqualTo(1);
        assertThat(outcome.setupProblems()).isEqualTo(1);
        for (String file : List.of("results.json", "report.html")) {
            assertThat(Files.readString(outcome.folder().resolve(file)))
                    .contains("a-bad.yaml", "provisioning-user-to-ldap.yaml", "wrong-sn.yaml");
        }
    }

    @Test
    @DisplayName("Should count a scenario stopped during a wait as stopped, not as a setup problem")
    void testStoppedCountsOnItsOwn() throws Exception {
        Path ws = workspace();
        scenario(ws, "a-wrong-sn.yaml", WRONG_SN);
        corpusScenario(ws, "provisioning-user-to-ldap.yaml");
        Recorder recorder = new Recorder();
        AtomicBoolean stop = new AtomicBoolean();
        recorder.onAttempt = () -> stop.set(true);

        RunOutcome outcome = new RunService(CLOCK, false).run(request(ws), recorder, stop::get);

        assertThat(outcome.stopped()).isTrue();
        assertThat(outcome.exitCode()).isEqualTo(ExitCodes.FAILED);
        assertThat(outcome.stoppedScenarios()).isEqualTo(1);
        assertThat(outcome.setupProblems()).isZero();
        assertThat(outcome.passed()).isZero();
        assertThat(outcome.findings()).isZero();
    }

    @Test
    @DisplayName("Should count a scenario stopped after its step found a problem as a finding, not as stopped")
    void testStoppedAfterFindingCountsAsFinding() throws Exception {
        Path ws = workspace();
        scenario(ws, "a-wrong-sn.yaml", WRONG_SN);
        Recorder recorder = new Recorder();
        AtomicBoolean stop = new AtomicBoolean();
        // The stop comes once the verify step has failed, before the cleanup.
        recorder.onStepFinished = step -> {
            if (!step.success()) {
                stop.set(true);
            }
        };

        RunOutcome outcome = new RunService(CLOCK, false).run(request(ws), recorder, stop::get);

        ScenarioResult result = recorder.finished.getFirst();
        assertThat(result.stopped()).isTrue();
        assertThat(result.skippedCleanup()).extracting(CleanupResult::type).containsExactly("ldap.delete");
        assertThat(outcome.findings()).isEqualTo(1);
        assertThat(outcome.stoppedScenarios()).isZero();
        assertThat(outcome.setupProblems()).isZero();
        assertThat(outcome.exitCode()).isEqualTo(ExitCodes.FAILED);
    }

    @Test
    @DisplayName("Should start no more scenarios after a stop between scenarios, each result written before it is told")
    void testStopBetweenScenarios() throws Exception {
        Path ws = workspace();
        corpusScenario(ws, "provisioning-user-to-ldap.yaml");
        scenario(ws, "wrong-sn.yaml", WRONG_SN);
        Recorder recorder = new Recorder();
        AtomicBoolean stop = new AtomicBoolean();
        List<String> resultsWhenTold = new ArrayList<>();
        recorder.onScenarioFinished = () -> {
            try {
                resultsWhenTold.add(Files.readString(ws.resolve("reports").resolve(RUN_ID).resolve("results.json")));
            } catch (java.io.IOException e) {
                resultsWhenTold.add("unreadable: " + e);
            }
            stop.set(true);
        };

        RunOutcome outcome = new RunService(CLOCK, false).run(request(ws), recorder, stop::get);

        assertThat(outcome.stopped()).isTrue();
        assertThat(outcome.total()).isEqualTo(2);
        assertThat(outcome.passed()).isEqualTo(1);
        assertThat(outcome.exitCode()).isEqualTo(ExitCodes.FAILED);
        assertThat(recorder.events).contains("scenarioFinished provisioning-user-to-ldap.yaml true")
                .doesNotContain("scenarioStarted wrong-sn.yaml");
        assertThat(recorder.events.getLast()).isEqualTo("runFinished");
        assertThat(resultsWhenTold).singleElement().asString().contains("provisioning-user-to-ldap.yaml");
    }

    @Test
    @DisplayName("Should hear test keys for a group, and start no more of its cases after a stop between them")
    void testStopMidGroup() throws Exception {
        Path ws = workspace();
        corpusScenario(ws, "group-user-lifecycle-in-ldap.yaml");
        Recorder recorder = new Recorder();
        AtomicBoolean stop = new AtomicBoolean();
        List<String> sections = new ArrayList<>();
        recorder.onStepFinished = step -> sections.add(step.section());
        recorder.onScenarioFinished = () -> stop.set(true);

        RunOutcome outcome = new RunService(CLOCK, false).run(request(ws), recorder, stop::get);

        String file = "group-user-lifecycle-in-ldap.yaml";
        assertThat(recorder.events.getFirst()).isEqualTo("runStarted " + RUN_ID + " [" + file + "#create - attributes, "
                + file + "#modify - department, " + file + "#override - no setup, " + file + "#fixture override]");
        assertThat(recorder.events).contains("scenarioStarted " + file + "#create - attributes")
                .doesNotContain("scenarioStarted " + file + "#modify - department");
        assertThat(recorder.finished).singleElement().satisfies(result -> {
            assertThat(result.key()).isEqualTo(file + "#create - attributes");
            assertThat(result.group()).isEqualTo("User lifecycle in the directory");
        });
        // The live step events say which section each step came from.
        assertThat(sections).containsExactly("setup", "setup", "steps");
        assertThat(outcome.stopped()).isTrue();
        assertThat(outcome.total()).isEqualTo(4);
        assertThat(outcome.passed()).isEqualTo(1);
        assertThat(outcome.stoppedScenarios()).isLessThanOrEqualTo(1);
        assertThat(outcome.exitCode()).isEqualTo(ExitCodes.FAILED);
    }

    @Test
    @DisplayName("Should give an invalid test case a failed result with its group and name, and run its neighbour")
    void testInvalidCaseFailsAlone() throws Exception {
        Path ws = workspace();
        scenario(ws, "cases.yaml", """
                name: Cases
                tests:
                  - name: bad one
                    steps:
                      - no.such.step:
                          dn: x
                  - name: good one
                    steps:
                      - ldap.verify:
                          dn: "ou=users"
                          exists: true
                """);
        scenario(ws, "broken.yaml", "name: Broken\ntests: [ not, a, case ]\n");
        Recorder recorder = new Recorder();

        RunOutcome outcome = new RunService(CLOCK, false).run(request(ws), recorder, () -> false);

        assertThat(outcome.total()).isEqualTo(3);
        assertThat(outcome.passed()).isEqualTo(1);
        assertThat(recorder.events).doesNotContain("scenarioStarted cases.yaml#bad one", "scenarioStarted broken.yaml")
                .contains("scenarioStarted cases.yaml#good one");
        assertThat(recorder.finished).extracting(ScenarioResult::key)
                .containsExactly("broken.yaml", "cases.yaml#bad one", "cases.yaml#good one");
        assertThat(recorder.finished.get(0).group()).isNull();
        assertThat(recorder.finished.get(1).group()).isEqualTo("Cases");
        assertThat(recorder.finished.get(1).success()).isFalse();
        assertThat(recorder.finished.get(2).group()).isEqualTo("Cases");
        assertThat(recorder.finished.get(2).success()).isTrue();
    }

    private static void assertNoSecret(Recorder recorder) {
        String all = String.join("\n", recorder.texts.stream().map(String::valueOf).toList())
                + String.join("\n", recorder.events);
        for (String secret : List.of(LDAP_PASSWORD, REST_PASSWORD, DB_PASSWORD, TENANT_SECRET)) {
            assertThat(all).doesNotContain(secret);
        }
    }

    @Test
    @org.junit.jupiter.api.condition.DisabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
    @DisplayName("Should end a running command when the run is stopped, not wait for its timeout")
    void testStopReachesRunningCommand() throws Exception {
        String realHome = System.getProperty("user.home");
        Path home = Files.createDirectories(temp.resolve("home"));
        System.setProperty("user.home", home.toString());
        try {
            Path ws = workspace();
            Path settings = ws.resolve("config/application-lab.yml");
            Files.writeString(settings, Files.readString(settings).replace("    executor:",
                    "    commands:\n      sleeper:\n        executable: /bin/sleep\n        args: [\"60\"]\n"
                            + "        timeout: 60s\n    executor:"));
            LabFixture.scenario(ws, "sleeper.yaml", """
                    name: Sleeper
                    steps:
                      - exec.run:
                          command: sleeper
                    """);
            com.idm.test.connector.exec.client.RegisteredCommand command =
                    com.idm.test.runner.commands.CommandsCommandAccess.load(ws, "lab").get("sleeper");
            com.idm.test.runner.commands.ApprovalStore.inUserHome().approve(ws, "lab", "sleeper", command.hash());
            Recorder recorder = new Recorder();
            AtomicBoolean stop = new AtomicBoolean();
            Thread.ofPlatform().daemon().start(() -> {
                try {
                    Thread.sleep(3000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                stop.set(true);
            });
            long started = System.nanoTime();
            RunOutcome outcome = new RunService(CLOCK, false).run(new RunRequest(ws, "lab", List.of("sleeper.yaml"),
                    Locale.ENGLISH, Map.of()), recorder, stop::get);

            assertThat(java.time.Duration.ofNanos(System.nanoTime() - started)).isLessThan(java.time.Duration.ofSeconds(20));
            assertThat(outcome.stopped()).isTrue();
            StepResult step = recorder.finished.getFirst().steps().getFirst();
            assertThat(step.messageKey()).isEqualTo("step.exec.stopped");
        } finally {
            System.setProperty("user.home", realHome);
        }
    }

    @Test
    @DisplayName("A generated password under a key that looks harmless is masked in events, results and the report (ITF-33)")
    void testRunOutputsMaskGeneratedPassword() throws Exception {
        Path ws = workspace();
        LabFixture.scenario(ws, "masked.yaml", """
                name: Masked
                fixtures:
                  user:
                    generate: random-user
                steps:
                  - ldap.create:
                      dn: "cn=${user.userId},ou=users"
                      description: "sends ${user.password} to IdM"
                      attributes:
                        cn: "${user.userId}"
                        sn: "X"
                        title: "${user.password}"
                  - ldap.verify:
                      dn: "cn=${user.userId},ou=users"
                      expect:
                        title: "${user.password}"
                cleanup:
                  - ldap.delete: { dn: "cn=${user.userId},ou=users" }
                """);
        Recorder recorder = new Recorder();
        RunService service = new RunService(CLOCK, false);

        RunOutcome outcome = service.run(request(ws), recorder, () -> false);

        String password = service.lastSecretValues().values().stream()
                .filter(value -> value.length() == 16).findFirst().orElseThrow();
        assertThat(outcome.passed()).isEqualTo(1);
        String events = String.join("\n", recorder.texts.stream().map(String::valueOf).toList());
        assertThat(events).contains("****").doesNotContain(password);
        assertThat(Files.readString(outcome.folder().resolve("results.json"))).doesNotContain(password);
        assertThat(Files.readString(outcome.folder().resolve("report.html"))).doesNotContain(password);
        assertThat(Files.readString(outcome.folder().resolve("run.log"))).doesNotContain(password);
    }

    @Test
    @DisplayName("A policy's password is sent encrypted with the named key, and neither form appears in what the run writes (ITF-78)")
    void testPolicyPasswordEncryptedAndMasked() throws Exception {
        byte[] keyBytes = new byte[32];
        for (int i = 0; i < keyBytes.length; i++) {
            keyBytes[i] = (byte) (i * 5 + 1);
        }
        String key = java.util.Base64.getEncoder().encodeToString(keyBytes);
        Path ws = workspace();
        Path settings = ws.resolve("config/application-lab.yml");
        Files.writeString(settings, Files.readString(settings).replace("    executor:",
                "    password-policies:\n      usermgmt:\n        length: 12\n        symbols: 0\n"
                        + "    encryption:\n      usermgmt:\n        key: ${IDM_TEST_USERMGMT_AES}\n    executor:"));
        Files.writeString(ws.resolve("secrets.env"), "IDM_TEST_USERMGMT_AES=" + key + "\n", StandardOpenOption.APPEND);
        lab.wireMock().stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(
                urlEqualTo("/tenant-" + TENANT_SECRET + "/accounts")).willReturn(okJson("{\"id\": 7}")));
        LabFixture.scenario(ws, "encrypted.yaml", """
                name: Encrypted
                fixtures:
                  user:
                    generate: random-user
                    password: { policy: usermgmt }
                steps:
                  - rest.request:
                      target: tenant
                      method: POST
                      path: /accounts
                      body:
                        username: "${user.userId}"
                        password: "js:{ encrypt('usermgmt', user.password) }"
                """);
        Recorder recorder = new Recorder();
        RunService service = new RunService(CLOCK, false);

        RunOutcome outcome = service.run(request(ws), recorder, () -> false);

        assertThat(outcome.passed()).as(String.join("\n", recorder.events)).isEqualTo(1);
        String body = lab.wireMock().findAll(com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor(
                urlEqualTo("/tenant-" + TENANT_SECRET + "/accounts"))).getLast().getBodyAsString();
        String encrypted = body.replaceAll("(?s).*\"password\"\\s*:\\s*\"([^\"]+)\".*", "$1");
        byte[] all = java.util.Base64.getDecoder().decode(encrypted);
        javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, new javax.crypto.spec.SecretKeySpec(keyBytes, "AES"),
                new javax.crypto.spec.GCMParameterSpec(128, java.util.Arrays.copyOfRange(all, 0, 12)));
        String password = new String(cipher.doFinal(all, 12, all.length - 12), java.nio.charset.StandardCharsets.UTF_8);
        assertThat(password).matches("[A-Za-z0-9]{12}");
        String events = String.join("\n", recorder.texts.stream().map(String::valueOf).toList());
        for (String secret : List.of(password, encrypted, key)) {
            assertThat(events).doesNotContain(secret);
            assertThat(Files.readString(outcome.folder().resolve("results.json"))).doesNotContain(secret);
            assertThat(Files.readString(outcome.folder().resolve("report.html"))).doesNotContain(secret);
            assertThat(Files.readString(outcome.folder().resolve("run.log"))).doesNotContain(secret);
        }
    }

    @Test
    @DisplayName("A run naming an unknown encryption key is refused before anything connects (ITF-78)")
    void testUnknownEncryptionKeyRefused() throws Exception {
        Path ws = workspace();
        LabFixture.scenario(ws, "nokey.yaml", """
                name: No key
                steps:
                  - rest.request:
                      target: tenant
                      method: POST
                      path: /accounts
                      body: { password: "js:{ encrypt('missing', 'x') }" }
                """);
        Recorder recorder = new Recorder();

        RunOutcome outcome = new RunService(CLOCK, false).run(request(ws), recorder, () -> false);

        assertThat(recorder.events).anySatisfy(event -> assertThat(event).startsWith("refused runner.guard.encryptionKeyMissing"));
        assertThat(outcome.passed()).isZero();
    }

    @Test
    @DisplayName("A login target's token and login password appear nowhere the run writes (ITF-78)")
    void testLoginTokenMasked() throws Exception {
        String token = "Tok3n-From-Login-55";
        String loginPassword = "Login-Pass-Probe-8";
        Path ws = workspace();
        Path settings = ws.resolve("config/application-lab.yml");
        Files.writeString(settings, Files.readString(settings).replace("    executor:",
                "      usermgmt:\n        base-url: " + lab.wireMock().baseUrl() + "/um\n"
                        + "        login:\n          path: /auth-server/login\n          username: svc\n"
                        + "          password: ${IDM_TEST_UM_LOGIN}\n    executor:"));
        Files.writeString(ws.resolve("secrets.env"), "IDM_TEST_UM_LOGIN=" + loginPassword + "\n", StandardOpenOption.APPEND);
        lab.wireMock().stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo("/um/auth-server/login"))
                .willReturn(com.github.tomakehurst.wiremock.client.WireMock.aResponse().withStatus(200)
                        .withHeader("Authorization", "Bearer " + token)));
        lab.wireMock().stubFor(get(urlEqualTo("/um/v1/users/x")).willReturn(okJson("{\"echo\": \"" + token + "\"}")));
        LabFixture.scenario(ws, "login.yaml", """
                name: Login
                steps:
                  - http.request:
                      target: usermgmt
                      method: GET
                      path: /v1/users/x
                      description: "reads a user"
                """);
        Recorder recorder = new Recorder();

        RunOutcome outcome = new RunService(CLOCK, false).run(request(ws), recorder, () -> false);

        assertThat(outcome.passed()).as(String.join("\n", recorder.events)).isEqualTo(1);
        String events = String.join("\n", recorder.texts.stream().map(String::valueOf).toList());
        for (String secret : List.of(token, loginPassword)) {
            assertThat(events).doesNotContain(secret);
            assertThat(Files.readString(outcome.folder().resolve("results.json"))).doesNotContain(secret);
            assertThat(Files.readString(outcome.folder().resolve("report.html"))).doesNotContain(secret);
            assertThat(Files.readString(outcome.folder().resolve("run.log"))).doesNotContain(secret);
        }
    }
}
