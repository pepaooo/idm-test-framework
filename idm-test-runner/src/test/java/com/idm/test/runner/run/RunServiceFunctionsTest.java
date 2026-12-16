package com.idm.test.runner.run;

import com.idm.test.engine.result.ScenarioResult;
import com.idm.test.engine.result.StepResult;
import com.idm.test.engine.spi.FunctionEvidence;
import com.idm.test.engine.spi.Message;
import com.idm.test.runner.CommandLine;
import com.idm.test.runner.ExitCodes;
import com.idm.test.runner.LabFixture;
import com.idm.test.runner.Workspace;
import com.idm.test.runner.functions.FunctionApprovals;
import com.idm.test.runner.functions.FunctionSettings;
import com.idm.test.runner.functions.FunctionsCommand;
import com.idm.test.runner.functions.LibraryHash;
import com.idm.test.runner.functions.TestJars;
import com.idm.test.runner.functions.testjar.EmployeeIds;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.io.BufferedReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code idmtest run} with a workspace function library (ITF-99): the approval check before anything runs, a
 * JAR function in {@code function.call} and in an action field, the library's settings masked, and a broken
 * library refused. Against the embedded directory of {@link LabFixture}; approvals in a temporary home.
 */
@DisplayName("Run service with user functions")
class RunServiceFunctionsTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-16T09:00:00Z"), ZoneOffset.UTC);
    /** Reaches the run only through a settings reference: its variable name does not look secret. */
    private static final String SETTING_VALUE = "fn-code-5Wq8Zt";
    private static final Map<String, String> VARIABLES = Map.of("IDGEN_CODE", SETTING_VALUE);
    /** Written literally in the profile, under a key that looks secret. */
    private static final String LITERAL_SECRET = "abc123";

    private static final String LIBRARY = """
            function empId(prefix) {
              return Packages.com.idm.test.runner.functions.testjar.EmployeeIds.next(prefix);
            }
            function leak() {
              throw new Error('idgen refused ' + settings.idgenCode + ' with ' + settings.apiPassword);
            }
            """;

    private static final String CALLS = """
            name: Calls
            fixtures:
              user:
                generate: random-user
            steps:
              - function.call:
                  description: Next employee id from the JAR
                  function: empId
                  args: [ "HR" ]
                  as: employeeId
              - ldap.create:
                  dn: "cn=${user.userId},ou=users"
                  as: createdDn
                  attributes:
                    cn: "${user.userId}"
                    sn: "${user.lastName}"
                    title: "${employeeId}"
                    employeeType: "js:{ empId('AF') }"
              - ldap.verify:
                  dn: "${createdDn}"
                  expect:
                    title: HR-0042
                    employeeType: AF-0042
            cleanup:
              - ldap.delete:
                  dn: "${createdDn}"
            """;

    private static final String LEAK = """
            name: Leak
            steps:
              - function.call:
                  function: leak
            """;

    private static LabFixture lab;

    @TempDir
    Path temp;

    private String realHome;

    @BeforeAll
    static void startSystems() throws Exception {
        lab = LabFixture.start();
    }

    @AfterAll
    static void stopSystems() {
        if (lab != null) {
            lab.close();
        }
    }

    @BeforeEach
    void useTemporaryHome() throws Exception {
        realHome = System.getProperty("user.home");
        System.setProperty("user.home", Files.createDirectories(temp.resolve("home")).toString());
    }

    @AfterEach
    void restoreHome() {
        System.setProperty("user.home", realHome);
    }

    /** The lab workspace with the library, its JAR and its settings. */
    private Path workspace() throws Exception {
        Path ws = lab.workspace(temp.resolve("ws"), LabFixture.database(temp.resolve("db")), null);
        Files.createDirectories(ws.resolve("functions"));
        Files.writeString(ws.resolve("functions/ids.js"), LIBRARY);
        TestJars.jarOf(ws.resolve("functions/lib"), "employee-ids.jar", EmployeeIds.class);
        Path settings = ws.resolve("config/application-lab.yml");
        Files.writeString(settings, Files.readString(settings).replace("    executor:",
                "    functions:\n      settings:\n        idgenUrl: https://idgen.example.test\n"
                        + "        idgenCode: ${IDGEN_CODE}\n        apiPassword: " + LITERAL_SECRET
                        + "\n    executor:"));
        return ws;
    }

    /** The hash a run will compute: the library's files and the settings as the profile writes them. */
    private static String hashOf(Path ws) {
        StandardEnvironment environment = new StandardEnvironment();
        Map<String, Object> written = new LinkedHashMap<>();
        written.put("idm.test.functions.settings.idgenUrl", "https://idgen.example.test");
        written.put("idm.test.functions.settings.idgenCode", "${IDGEN_CODE}");
        written.put("idm.test.functions.settings.apiPassword", LITERAL_SECRET);
        environment.getPropertySources().addFirst(new MapPropertySource("profile", written));
        return LibraryHash.of(ws.resolve("functions"), FunctionSettings.from(environment));
    }

    private static RunOutcome run(Path ws, Recorder recorder, String scenario) {
        return new RunService(CLOCK, false).run(new RunRequest(ws, "lab", List.of(scenario), Locale.ENGLISH,
                VARIABLES), recorder, () -> false);
    }

    private static final class Recorder implements RunEvents {
        final List<String> refusals = new ArrayList<>();
        final List<ScenarioResult> finished = new ArrayList<>();

        @Override
        public void refused(Message reason, String text, String stackTrace) {
            refusals.add(text);
        }

        @Override
        public void scenarioFinished(ScenarioResult result) {
            finished.add(result);
        }
    }

    @Test
    @DisplayName("Should refuse, exit 2, a function.call while the library is not approved, naming the command")
    void testUnapprovedRefused() throws Exception {
        Path ws = workspace();
        LabFixture.scenario(ws, "calls.yaml", CALLS);
        Recorder recorder = new Recorder();

        RunOutcome outcome = run(ws, recorder, "calls.yaml");

        assertThat(outcome.exitCode()).isEqualTo(ExitCodes.CANNOT_START);
        assertThat(recorder.finished).isEmpty();
        assertThat(recorder.refusals).singleElement().asString()
                .contains("idmtest functions approve", hashOf(ws));
    }

    @Test
    @DisplayName("Should run an approved JAR function in function.call and in an action field, with its evidence")
    void testApprovedRun() throws Exception {
        Path ws = workspace();
        LabFixture.scenario(ws, "calls.yaml", CALLS);
        // Approved as `idmtest functions approve --yes` approves it (the workbench panel hashes the same way):
        // the hash a user approves must be the hash the run asks about.
        int approved = FunctionsCommand.run(CommandLine.parse("functions", "approve", "--yes", "--profile", "lab",
                        "--workspace", ws.toString()), new BufferedReader(new StringReader("")),
                new PrintStream(OutputStream.nullOutputStream()), new PrintStream(OutputStream.nullOutputStream()),
                FunctionApprovals.inUserHome());
        assertThat(approved).isEqualTo(ExitCodes.OK);
        String hash = FunctionsCommand.library(Workspace.open(ws), "lab").hash();
        Recorder recorder = new Recorder();

        RunOutcome outcome = run(ws, recorder, "calls.yaml");

        assertThat(recorder.refusals).isEmpty();
        ScenarioResult result = recorder.finished.getFirst();
        assertThat(result.success()).as(String.valueOf(result)).isTrue();
        assertThat(outcome.exitCode()).isEqualTo(ExitCodes.OK);
        StepResult call = result.steps().getFirst();
        assertThat(call.evidence()).isInstanceOfSatisfying(FunctionEvidence.class, evidence -> {
            assertThat(evidence.function()).isEqualTo("empId");
            assertThat(evidence.result()).isEqualTo("HR-0042");
            assertThat(evidence.libraryHash()).isEqualTo(hash);
        });
        assertThat(result.steps().get(1).functionCalls()).singleElement()
                .satisfies(evidence -> assertThat(evidence.field()).contains("employeeType"));
        assertThat(Files.readString(outcome.folder().resolve("results.json"))).contains("\"functionCalls\"", "HR-0042", hash);
        assertThat(Files.readString(outcome.folder().resolve("report.html")))
                .contains("empId · from ids.js", "HR-0042", "empId · attributes.employeeType");
    }

    @Test
    @DisplayName("Should mask settings values a function throws (a reference, a literal under a secret key) everywhere")
    void testSettingMasked() throws Exception {
        Path ws = workspace();
        LabFixture.scenario(ws, "leak.yaml", LEAK);
        FunctionApprovals.inUserHome().approve(ws, "lab", hashOf(ws));
        Recorder recorder = new Recorder();

        RunOutcome outcome = run(ws, recorder, "leak.yaml");

        assertThat(outcome.exitCode()).isEqualTo(ExitCodes.FAILED);
        assertThat(recorder.finished.getFirst().toString()).doesNotContain(SETTING_VALUE)
                .doesNotContain(LITERAL_SECRET);
        String results = Files.readString(outcome.folder().resolve("results.json"));
        assertThat(results).contains("idgen refused **** with ****")
                .doesNotContain(SETTING_VALUE).doesNotContain(LITERAL_SECRET);
        for (String file : List.of("report.html", "run.log")) {
            assertThat(Files.readString(outcome.folder().resolve(file))).as(file)
                    .doesNotContain(SETTING_VALUE).doesNotContain(LITERAL_SECRET);
        }
    }

    @Test
    @DisplayName("Should refuse, exit 2, a library that does not compile, naming the file")
    void testBrokenLibrary() throws Exception {
        Path ws = workspace();
        Files.writeString(ws.resolve("functions/broken.js"), "function broken( {\n");
        LabFixture.scenario(ws, "calls.yaml", CALLS);
        Recorder recorder = new Recorder();

        RunOutcome outcome = run(ws, recorder, "calls.yaml");

        assertThat(outcome.exitCode()).isEqualTo(ExitCodes.CANNOT_START);
        assertThat(recorder.refusals).singleElement().asString().contains("broken.js");
    }
}
