package com.idm.test.runner.ui.api;

import com.idm.test.engine.ScenarioLoader;
import com.idm.test.engine.ValidationException;
import com.idm.test.engine.i18n.Messages;
import com.idm.test.runner.InitCommand;
import com.idm.test.runner.ui.StepSchema;
import com.idm.test.runner.ui.UiCommand;
import com.idm.test.runner.ui.UiHttp;
import com.idm.test.runner.ui.UiHttp.Response;
import com.idm.test.runner.ui.UiServer;
import com.idm.test.wiring.EngineFactory;
import com.idm.test.wiring.StepRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The Problems panel's API and the editor's schema, over HTTP against a running workbench. */
@DisplayName("Workbench validation API")
class ValidationControllerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** An obviously fake value that must never come back in a response. */
    private static final String FAKE = "Fake-Secret-123";

    /** The warning in a scenario: its ${…} reaches fixtures and bindings only, never the environment. */
    private static final String SCENARIO_TEXT =
            "a password is written in plain text — declare a fixture and reference it with ${…} instead";
    private static final String SETTINGS_TEXT =
            "a password is written in plain text — use ${IDM_TEST_…} and put the value in secrets.env";

    @TempDir
    static Path temp;
    private static Path workspace;
    private static UiServer server;

    @BeforeAll
    static void start() {
        workspace = temp.resolve("ws");
        InitCommand.run(workspace, new PrintStream(OutputStream.nullOutputStream()));
        server = UiCommand.start(0, Locale.ENGLISH, workspace);
    }

    @AfterAll
    static void stop() throws Exception {
        if (server != null) {
            server.close();
        }
    }

    private static final String TYPO = """
            name: verify a user
            steps:
              - ldap.verify:
                  dn: cn=jdoe,ou=users,o=lab
                  expct:
                    cn: jdoe
            """;

    // --- scenarios ----------------------------------------------------------------------------

    @Test
    @DisplayName("A typo'd parameter is an error on its own line, with the message idmtest validate gives")
    void testTypoOnItsLine() throws Exception {
        Response response = validate("scenarios/users/typo.yaml", TYPO);

        assertThat(response.status()).as(response.body()).isEqualTo(200);
        List<JsonNode> problems = problems(response);
        assertThat(problems).hasSize(1);
        JsonNode problem = problems.getFirst();
        assertThat(problem.propertyNames()).containsExactlyInAnyOrder("severity", "line", "column", "message", "key");
        assertThat(problem.get("severity").asString()).isEqualTo("error");
        assertThat(problem.get("line").asInt()).isEqualTo(5);
        assertThat(problem.get("column").asInt()).isEqualTo(7);
        assertThat(problem.get("key").asString()).isEqualTo("validation.step.unknownParam");
        assertThat(problem.get("message").asString()).isEqualTo(cliMessage("users/typo.yaml", TYPO));
    }

    @Test
    @DisplayName("A missing parameter is an error on the step's line; Spanish when the request asks for it")
    void testMissingParamOnStepLine() throws Exception {
        String yaml = "name: x\nsteps:\n  - ldap.create:\n      attributes: {cn: x}\n  - ldap.verify: {}\n";

        JsonNode problem = problems(validate("scenarios/x.yaml", yaml)).getFirst();
        assertThat(problem.get("line").asInt()).isEqualTo(3);
        assertThat(problem.get("column").asInt()).isEqualTo(5);
        assertThat(problem.get("key").asString()).isEqualTo("validation.step.missingParam");

        JsonNode spanish = problems(validate("scenarios/x.yaml", yaml, Map.of("Accept-Language", "es"))).getFirst();
        assertThat(spanish.get("message").asString()).contains("paso 1").contains("falta el parámetro");
    }

    @Test
    @DisplayName("A problem in a cleanup entry or a fixture points at it; a file-level problem at line 1")
    void testOtherLocations() throws Exception {
        String cleanup = "name: x\nsteps:\n  - ldap.delete: {dn: a}\ncleanup:\n  - ldap.delete:\n      dn: a\n      wait: true\n";
        JsonNode problem = problems(validate("scenarios/x.yaml", cleanup)).getFirst();
        assertThat(problem.get("line").asInt()).isEqualTo(7);
        assertThat(problem.get("key").asString()).isEqualTo("validation.cleanup.reserved");

        String fixture = "name: x\nfixtures:\n  user:\n    generate: nope\nsteps:\n  - ldap.delete: {dn: a}\n";
        problem = problems(validate("scenarios/x.yaml", fixture)).getFirst();
        assertThat(problem.get("line").asInt()).isEqualTo(3);
        assertThat(problem.get("key").asString()).isEqualTo("validation.fixture.unknownGenerator");

        problem = problems(validate("scenarios/x.yaml", "description: no name\n")).getFirst();
        assertThat(problem.get("line").asInt()).isEqualTo(1);
        assertThat(problem.get("column").asInt()).isEqualTo(1);
        assertThat(problem.get("key").asString()).isEqualTo("validation.load.nameRequired");
    }

    private static final String GROUP = """
            name: users
            setup:
              - ldap.create:
                  dn: cn=a,o=lab
                  attributes: {cn: a}
            tests:
              - name: fine
                steps:
                  - ldap.verify: {dn: "cn=a,o=lab", exists: true}
              - name: typo
                steps:
                  - ldap.verify: {dn: "cn=a,o=lab", exists: true}
                  - ldap.verify:
                      dn: cn=a,o=lab
                      expct: {cn: a}
              - name: missing
                setup: []
                steps:
                  - ldap.create: {attributes: {cn: x}}
            """;

    @Test
    @DisplayName("A group file lists one problem per broken test case, each on its offending step's line")
    void testGroupProblemsPerCase() throws Exception {
        List<JsonNode> problems = problems(validate("scenarios/users/group.yaml", GROUP));

        assertThat(problems).extracting(p -> p.get("key").asString(), p -> p.get("line").asInt())
                .containsExactly(org.assertj.core.groups.Tuple.tuple("validation.step.unknownParam", 15),
                        org.assertj.core.groups.Tuple.tuple("validation.step.missingParam", 19));
        assertThat(problems.get(0).get("message").asString()).contains("users/group.yaml").contains("typo")
                .contains("step 2");
        assertThat(problems.get(1).get("message").asString()).contains("missing").contains("step 1");
    }

    @Test
    @DisplayName("A group's setup, cleanup, a case fixture and the group structure point at their own lines")
    void testGroupLocations() throws Exception {
        String setup = "name: g\nsetup:\n  - ldap.verify:\n      wait: nope\n      dn: a\n"
                + "tests:\n  - name: one\n    steps:\n      - ldap.verify: {dn: a, exists: true}\n";
        JsonNode problem = problems(validate("scenarios/g.yaml", setup)).getFirst();
        assertThat(problem.get("line").asInt()).isEqualTo(4);
        assertThat(problem.get("key").asString()).isEqualTo("validation.step.invalidWait");

        String cleanup = "name: g\ncleanup:\n  - ldap.delete:\n      dn: a\n      wait: true\n"
                + "tests:\n  - name: one\n    steps:\n      - ldap.verify: {dn: a, exists: true}\n";
        problem = problems(validate("scenarios/g.yaml", cleanup)).getFirst();
        assertThat(problem.get("line").asInt()).isEqualTo(5);

        String fixture = "name: g\ntests:\n  - name: one\n    steps:\n      - ldap.verify: {dn: a, exists: true}\n"
                + "  - name: two\n    fixtures:\n      user:\n        generate: nope\n"
                + "    steps:\n      - ldap.verify: {dn: a, exists: true}\n";
        problem = problems(validate("scenarios/g.yaml", fixture)).getFirst();
        assertThat(problem.get("line").asInt()).isEqualTo(8);
        assertThat(problem.get("key").asString()).isEqualTo("validation.fixture.unknownGenerator");

        String unknownKey = "name: g\ntests:\n  - name: one\n    steps:\n      - ldap.verify: {dn: a, exists: true}\n"
                + "    stpes: []\n";
        problem = problems(validate("scenarios/g.yaml", unknownKey)).getFirst();
        assertThat(problem.get("line").asInt()).isEqualTo(6);
        assertThat(problem.get("key").asString()).isEqualTo("validation.load.testUnknownKey");

        String duplicate = "name: g\ntests:\n  - name: one\n    steps: []\n  - name: one\n    steps: []\n";
        problem = problems(validate("scenarios/g.yaml", duplicate)).getFirst();
        assertThat(problem.get("line").asInt()).isEqualTo(5);

        String shape = "name: g\nsetup:\n  - ldap.verify: {dn: a, exists: true}\ntests:\n  - name: one\n    steps:\n"
                + "      - ldap.verify: {dn: a, exists: true}\n      - just text\n";
        problem = problems(validate("scenarios/g.yaml", shape)).getFirst();
        assertThat(problem.get("line").asInt()).isEqualTo(8);
        assertThat(problem.get("key").asString()).isEqualTo("validation.load.entryShape");

        String params = "name: g\ntests:\n  - name: one\n    steps:\n      - ldap.verify: {dn: a, exists: true}\n"
                + "  - name: two\n    steps:\n      - ldap.verify: {dn: a, exists: true}\n      - ldap.verify: text\n";
        problem = problems(validate("scenarios/g.yaml", params)).getFirst();
        assertThat(problem.get("line").asInt()).isEqualTo(9);
        assertThat(problem.get("key").asString()).isEqualTo("validation.load.paramsNotMap");

        String notList = "name: g\ntests:\n  - name: one\n    steps:\n      - ldap.verify: {dn: a, exists: true}\n"
                + "  - name: two\n    steps: nope\n";
        problem = problems(validate("scenarios/g.yaml", notList)).getFirst();
        assertThat(problem.get("line").asInt()).isEqualTo(7);
        assertThat(problem.get("key").asString()).isEqualTo("validation.load.sectionNotList");

        String noSteps = "name: g\ntests:\n  - name: one\n    steps: []\n";
        problem = problems(validate("scenarios/g.yaml", noSteps)).getFirst();
        assertThat(problem.get("line").asInt()).isEqualTo(4);
        assertThat(problem.get("key").asString()).isEqualTo("validation.noSteps");
    }

    @Test
    @DisplayName("A misshapen entry lands on the reported case's part, not another section's entry at that index")
    void testGroupLoaderEntryBySection() throws Exception {
        String ok = "      - ldap.verify: {dn: a, exists: true}\n";
        String twoBad = "name: g\nsetup:\n  - ldap.verify: {dn: a, exists: true}\n  - just text\ntests:\n"
                + "  - name: one\n    steps:\n" + ok + ok
                + "  - name: two\n    steps:\n" + ok + "      - just text\n";
        JsonNode problem = problems(validate("scenarios/g.yaml", twoBad)).getFirst();
        assertThat(problem.get("key").asString()).isEqualTo("validation.load.entryShape");
        assertThat(problem.get("message").asString()).contains("test case \"two\", steps step 2");
        assertThat(problem.get("line").asInt()).isEqualTo(13);

        String groupSetup = "name: g\nsetup:\n  - ldap.verify: {dn: a, exists: true}\n  - just text\ntests:\n"
                + "  - name: one\n    setup: []\n    steps:\n" + ok + "      - just text\n";
        problem = problems(validate("scenarios/g.yaml", groupSetup)).getFirst();
        assertThat(problem.get("message").asString()).contains("test case \"one\", steps step 2");
        assertThat(problem.get("line").asInt()).isEqualTo(10);

        String caseSetup = "name: g\nsetup:\n  - ldap.verify: {dn: a, exists: true}\ntests:\n"
                + "  - name: one\n    setup:\n      - ldap.verify: text\n    steps:\n" + ok;
        problem = problems(validate("scenarios/g.yaml", caseSetup)).getFirst();
        assertThat(problem.get("key").asString()).isEqualTo("validation.load.paramsNotMap");
        assertThat(problem.get("message").asString()).contains("test case \"one\", setup step 1");
        assertThat(problem.get("line").asInt()).isEqualTo(7);

        String groupOnly = "name: g\nsetup:\n  - ldap.verify: {dn: a, exists: true}\n  - just text\ntests:\n"
                + "  - name: one\n    steps:\n" + ok + "      - ldap.verify: {dn: a, exists: true}\n";
        problem = problems(validate("scenarios/g.yaml", groupOnly)).getFirst();
        assertThat(problem.get("message").asString()).contains("group setup step 2");
        assertThat(problem.get("line").asInt()).isEqualTo(4);

        String cleanups = "name: g\ncleanup:\n  - just text\ntests:\n  - name: one\n    steps:\n" + ok
                + "    cleanup:\n      - ldap.delete: {dn: a}\n";
        problem = problems(validate("scenarios/g.yaml", cleanups)).getFirst();
        assertThat(problem.get("message").asString()).contains("group cleanup entry 1");
        assertThat(problem.get("line").asInt()).isEqualTo(3);

        String caseCleanup = "name: g\ncleanup:\n  - ldap.delete: {dn: a}\ntests:\n  - name: one\n    steps:\n" + ok
                + "    cleanup:\n      - ldap.delete: text\n";
        problem = problems(validate("scenarios/g.yaml", caseCleanup)).getFirst();
        assertThat(problem.get("message").asString()).contains("test case \"one\", cleanup step 1");
        assertThat(problem.get("line").asInt()).isEqualTo(9);
    }

    @Test
    @DisplayName("A valid scenario whose password is a ${…} reference has no problems; ${IDM_TEST_PW} is no warning")
    void testValidHasNoProblems() throws Exception {
        String yaml = "name: x\nfixtures:\n  user:\n    generate: random-user\nsteps:\n  - ldap.create:\n"
                + "      dn: cn=a,o=lab\n      attributes:\n        cn: a\n        userPassword: ${user.password}\n";
        assertThat(problems(validate("scenarios/x.yaml", yaml))).isEmpty();

        String env = "name: x\nsteps:\n  - ldap.create:\n      dn: cn=a,o=lab\n"
                + "      attributes:\n        cn: a\n        userPassword: ${IDM_TEST_PW}\n";
        assertThat(problems(validate("scenarios/x.yaml", env)))
                .as("the validator's own unknown-reference error only")
                .extracting(p -> p.get("severity").asString()).containsExactly("error");
    }

    @Test
    @DisplayName("A plain password is a warning on its line, in the request's language, and is never echoed")
    void testPlainPasswordWarning() throws Exception {
        String yaml = "name: x\nsteps:\n  - ldap.create:\n      dn: cn=a,o=lab\n"
                + "      attributes:\n        cn: a\n        userPassword: " + FAKE + "\n";

        Response response = validate("scenarios/x.yaml", yaml);
        List<JsonNode> problems = problems(response);
        assertThat(problems).hasSize(1);
        assertThat(problems.getFirst().get("severity").asString()).isEqualTo("warning");
        assertThat(problems.getFirst().get("line").asInt()).isEqualTo(7);
        assertThat(problems.getFirst().get("key").asString()).isEqualTo("ui.lint.plainSecret");
        assertThat(problems.getFirst().get("message").asString())
                .isEqualTo(SCENARIO_TEXT);
        assertThat(response.body()).doesNotContain(FAKE);

        Response spanish = validate("scenarios/x.yaml", yaml, Map.of("Accept-Language", "es"));
        assertThat(problems(spanish).getFirst().get("message").asString())
                .contains("contraseña").contains("fixture").contains("${…}").doesNotContain("secrets.env");
        assertThat(problems(spanish).getFirst().get("key").asString()).isEqualTo("ui.lint.plainSecret");
    }

    @Test
    @DisplayName("Errors and warnings together, sorted by line")
    void testErrorAndWarning() throws Exception {
        // passwd is unknown to ldap.create (an error) and looks secret (a warning); password: is a
        // parameter since ITF-33.
        String yaml = "name: x\nsteps:\n  - ldap.create:\n      dn: cn=a,o=lab\n      passwd: " + FAKE + "\n";

        Response response = validate("scenarios/x.yaml", yaml);
        List<JsonNode> problems = problems(response);
        assertThat(problems).extracting(p -> p.get("severity").asString()).containsExactly("error", "warning");
        assertThat(problems).extracting(p -> p.get("line").asInt()).containsExactly(5, 5);
        assertThat(response.body()).doesNotContain(FAKE);
    }

    @Test
    @DisplayName("A YAML error on a password's line has the parser's position, and does not echo the password")
    void testParseErrorDoesNotEchoSecret() throws Exception {
        String yaml = "name: x\nsteps:\n  - ldap.create:\n      dn: cn=a,o=lab\n      userPassword: \"" + FAKE + "\n";
        Response response = validate("scenarios/x.yaml", yaml);

        assertThat(response.body()).doesNotContain(FAKE);
        JsonNode error = problems(response).stream().filter(p -> p.get("severity").asString().equals("error"))
                .findFirst().orElseThrow();
        assertThat(error.get("key").asString()).isEqualTo("validation.load.parse");
        assertThat(error.get("line").asInt()).isEqualTo(5);
        assertThat(error.get("message").asString()).startsWith("x.yaml: could not parse YAML at line ").doesNotContain("\n");

        // flow style: the parser's excerpt of the line would show the password, and masking by value cannot find it
        String flow = "name: x\nsteps:\n  - ldap.create: {dn: a, attributes: {userPassword: \"" + FAKE + "}}\n";
        Response flowResponse = validate("scenarios/x.yaml", flow);
        assertThat(flowResponse.body()).doesNotContain(FAKE);
        assertThat(problems(flowResponse).getFirst().get("line").asInt()).isEqualTo(3);
    }

    @Test
    @DisplayName("A scenario file whose name contains # is one problem: rename the file")
    void testHashInFileName() throws Exception {
        List<JsonNode> problems = problems(validate("scenarios/a#b.yaml", "name: x\nsteps:\n  - ldap.delete: {dn: a}\n"));

        assertThat(problems).singleElement()
                .satisfies(problem -> assertThat(problem.get("message").asString()).contains("may not contain \"#\""));
    }

    @Test
    @DisplayName("A YAML error is placed where the YAML parser found it")
    void testParseErrorPosition() throws Exception {
        JsonNode error = problems(validate("scenarios/x.yaml", "name: x\nsteps:\n\t- ldap.delete: {dn: a}\n")).getFirst();

        assertThat(error.get("line").asInt()).isEqualTo(3);
        assertThat(error.get("column").asInt()).isEqualTo(1);
        assertThat(error.get("message").asString()).contains("TAB");
    }

    @Test
    @DisplayName("A validator message about a password's value does not echo it")
    void testValidatorMessageDoesNotEchoSecret() throws Exception {
        String yaml = "name: x\nsteps:\n  - ldap.create:\n      dn: cn=a,o=lab\n"
                + "      attributes:\n        userPassword: js:{ " + FAKE + " + }\n";

        Response response = validate("scenarios/x.yaml", yaml);

        assertThat(problems(response)).isNotEmpty();
        assertThat(response.body()).doesNotContain(FAKE);
    }

    // --- settings files, paths ----------------------------------------------------------------

    @Test
    @DisplayName("A settings file gets only the password check, not scenario validation")
    void testConfigFileLintOnly() throws Exception {
        String yaml = "idm:\n  test:\n    ldap:\n      password: " + FAKE + "\n";

        Response response = validate("config/application-lab.yml", yaml);

        List<JsonNode> problems = problems(response);
        assertThat(problems).hasSize(1);
        assertThat(problems.getFirst().get("severity").asString()).isEqualTo("warning");
        assertThat(problems.getFirst().get("line").asInt()).isEqualTo(4);
        assertThat(problems.getFirst().get("key").asString()).isEqualTo("ui.lint.plainSecret");
        assertThat(problems.getFirst().get("message").asString()).isEqualTo(SETTINGS_TEXT);
        assertThat(response.body()).doesNotContain(FAKE);
        assertThat(problems(validate("config/application-lab.yml", yaml, Map.of("Accept-Language", "es")))
                .getFirst().get("message").asString())
                .contains("contraseña").contains("${IDM_TEST_…}").contains("secrets.env");
        assertThat(problems(validate("config/application-lab.yml", "idm:\n  test: {}\n"))).isEmpty();
    }

    @Test
    @DisplayName("secrets.env is never accepted; paths outside scenarios/ and config/ are refused")
    void testRefusedPaths() throws Exception {
        assertError(validate("secrets.env", "IDM_TEST_PW=" + FAKE + "\n"), "ui.validate.secretsFile");
        assertError(validate("config/secrets.env", "x"), "ui.validate.secretsFile");
        for (String path : List.of("", "/etc/x.yaml", "../x.yaml", "scenarios/../x.yaml", "notes.yaml",
                "scenarios/x.txt", "config/sub/application-x.yml", "scenarios\\x.yaml", "scenarios//x.yaml",
                "functions/notes.txt", "functions/lib/x.jar", "functions/.x.js", "x.js")) {
            assertError(validate(path, "name: x\n"), "ui.validate.badPath");
        }
        assertError(UiHttp.send(server, "POST", "/api/validate", "{\"path\":\"scenarios/x.yaml\"}"), "ui.request.invalid");
        assertError(UiHttp.send(server, "POST", "/api/validate", "{\"content\":\"name: x\"}"), "ui.validate.badPath");
    }

    @Test
    @DisplayName("Validating never writes the file")
    void testNeverWrites() throws Exception {
        Path existing = workspace.resolve("scenarios/keep.yaml");
        Files.writeString(existing, "name: keep\n");

        validate("scenarios/keep.yaml", TYPO);
        validate("scenarios/new.yaml", TYPO);

        assertThat(Files.readString(existing)).isEqualTo("name: keep\n");
        assertThat(workspace.resolve("scenarios/new.yaml")).doesNotExist();
    }

    @Test
    @DisplayName("Without an open workspace the content is still validated")
    void testNoWorkspace() throws Exception {
        try (UiServer bare = UiCommand.start(0, Locale.ENGLISH)) {
            Response response = UiHttp.send(bare, "POST", "/api/validate",
                    JSON.writeValueAsString(Map.of("path", "scenarios/users/typo.yaml", "content", TYPO)));
            assertThat(response.status()).as(response.body()).isEqualTo(200);
            assertThat(problems(response)).extracting(p -> p.get("line").asInt()).containsExactly(5);
        }
    }

    // --- the function library -----------------------------------------------------------------

    private static final String NAMING = "function loginName(a, b) { return a + b; }\n";
    private static final String REBINDS = """
            name: rebinds
            steps:
              - set:
                  loginName: "js:{ loginName('a', 'b') }"
            """;

    @Test
    @DisplayName("A scenario is validated against the workspace's function library, as idmtest validate does")
    void testScenarioSeesTheLibrary() throws Exception {
        Path naming = workspace.resolve("functions/naming.js");
        // without the library, the call names nothing known
        assertThat(problems(validate("scenarios/rebinds.yaml", REBINDS))).extracting(p -> p.get("key").asString())
                .containsExactly("validation.ref.unknown");
        Files.writeString(naming, NAMING);
        try {
            List<JsonNode> problems = problems(validate("scenarios/rebinds.yaml", REBINDS));
            assertThat(problems).hasSize(1);
            assertThat(problems.getFirst().get("key").asString()).isEqualTo("validation.binding.functionName");
            assertThat(problems.getFirst().get("message").asString()).contains("loginName", "functions folder");
        } finally {
            Files.delete(naming);
        }
    }

    @Test
    @DisplayName("A scenario next to a library that does not load says so, naming the file")
    void testScenarioWithBrokenLibrary() throws Exception {
        Path broken = workspace.resolve("functions/broken.js");
        Files.writeString(broken, "function broken( {\n");
        try {
            List<JsonNode> problems = problems(validate("scenarios/rebinds.yaml", REBINDS));
            assertThat(problems).hasSize(1);
            assertThat(problems.getFirst().get("key").asString()).isEqualTo("validation.functions.syntax");
            assertThat(problems.getFirst().get("message").asString()).contains("broken.js", "does not compile");
        } finally {
            Files.delete(broken);
        }
    }

    @Test
    @DisplayName("A library file is validated as the library loads it: a syntax error on its line, a clash on its declaration")
    void testFunctionFile() throws Exception {
        assertThat(problems(validate("functions/hr/ids.js", "function nextId(prefix) {\n  return prefix + 1;\n}\n")))
                .isEmpty();

        List<JsonNode> syntax = problems(validate("functions/hr/ids.js", "function nextId(prefix) {\n  return prefix +;\n}\n"));
        assertThat(syntax).hasSize(1);
        assertThat(syntax.getFirst().get("severity").asString()).isEqualTo("error");
        assertThat(syntax.getFirst().get("key").asString()).isEqualTo("validation.functions.syntax");
        assertThat(syntax.getFirst().get("line").asInt()).isEqualTo(2);
        assertThat(syntax.getFirst().get("message").asString()).contains("hr/ids.js", "line 2");

        List<JsonNode> reserved = problems(validate("functions/hr/ids.js", "// helpers\n\nfunction encrypt(x) { return x; }\n"));
        assertThat(reserved).extracting(p -> p.get("key").asString()).containsExactly("validation.functions.reserved");
        assertThat(reserved.getFirst().get("line").asInt()).isEqualTo(3);

        // the edited text replaces the file on disk; the other files are read from disk
        Path naming = workspace.resolve("functions/naming.js");
        Files.writeString(naming, NAMING);
        try {
            assertThat(problems(validate("functions/naming.js", "function loginName(a) { return a; }\n"))).isEmpty();
            List<JsonNode> duplicate = problems(validate("functions/hr/ids.js", "\nfunction loginName(x) { return x; }\n"));
            assertThat(duplicate).extracting(p -> p.get("key").asString()).containsExactly("validation.functions.duplicate");
            assertThat(duplicate.getFirst().get("line").asInt()).isEqualTo(2);
            assertThat(duplicate.getFirst().get("message").asString()).contains("naming.js", "hr/ids.js");
        } finally {
            Files.delete(naming);
        }
        assertThat(workspace.resolve("functions/hr")).doesNotExist();

        // a .js file in functions/lib/ is a library file too
        assertThat(problems(validate("functions/lib/helper.js", "function helper( {\n"))).extracting(p -> p.get("key").asString())
                .containsExactly("validation.functions.syntax");
    }

    // --- schema -------------------------------------------------------------------------------

    @Test
    @DisplayName("GET /api/schema/scenario serves the step-vocabulary schema, the same every time")
    void testSchema() throws Exception {
        Response first = UiHttp.get(server, "/api/schema/scenario");
        Response second = UiHttp.get(server, "/api/schema/scenario");

        assertThat(first.status()).isEqualTo(200);
        assertThat(first.header("Content-Type")).startsWith("application/json");
        assertThat(JSON.readTree(first.body())).isEqualTo(JSON.readTree(StepSchema.of(StepRegistry.forValidation())));
        assertThat(second.body()).isEqualTo(first.body());
    }

    // --- helpers ------------------------------------------------------------------------------

    private static Response validate(String path, String content) throws IOException {
        return validate(path, content, Map.of());
    }

    private static Response validate(String path, String content, Map<String, String> headers) throws IOException {
        return UiHttp.send(server, "POST", "/api/validate",
                JSON.writeValueAsString(Map.of("path", path, "content", content)), headers);
    }

    private static List<JsonNode> problems(Response response) {
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        JsonNode body = JSON.readTree(response.body());
        assertThat(body.propertyNames()).containsExactly("problems");
        return body.get("problems").valueStream().toList();
    }

    private static void assertError(Response response, String key) {
        assertThat(response.status()).as(response.body()).isEqualTo(400);
        JsonNode body = JSON.readTree(response.body());
        assertThat(body.get("key").asString()).isEqualTo(key);
        assertThat(body.get("message").asString()).isNotBlank();
        assertThat(response.body()).doesNotContain(FAKE);
    }

    private static ByteArrayInputStream in(String yaml) {
        return new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8));
    }

    /** What {@code idmtest validate} prints for the same content. */
    private static String cliMessage(String name, String yaml) {
        try {
            EngineFactory.validator(StepRegistry.forValidation()).validate(ScenarioLoader.load(in(yaml), name), name);
            throw new AssertionError("expected a validation error");
        } catch (ValidationException e) {
            return Messages.render(e.detail(), Locale.ENGLISH);
        }
    }
}
