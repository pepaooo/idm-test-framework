package com.idm.test.runner;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("idmtest validate")
class ValidateCommandTest {

    private static final String GOOD = """
            name: good
            steps:
              - ldap.delete:
                  dn: "cn=x,ou=users"
            """;
    private static final String BAD = """
            name: bad
            steps:
              - no.such.step:
                  dn: x
            """;

    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    @TempDir
    Path ws;

    @BeforeEach
    void workspace() throws Exception {
        Files.createDirectories(ws.resolve("scenarios"));
        Files.writeString(ws.resolve("scenarios/good.yaml"), GOOD);
        Files.writeString(ws.resolve("scenarios/bad.yaml"), BAD);
    }

    private int validate(String... extra) {
        String[] args = new String[extra.length + 3];
        args[0] = "validate";
        args[1] = "--workspace";
        args[2] = ws.toString();
        System.arraycopy(extra, 0, args, 3, extra.length);
        return IdmTest.run(args, new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                new PrintStream(errBytes, true, StandardCharsets.UTF_8));
    }

    private String out() {
        return outBytes.toString(StandardCharsets.UTF_8);
    }

    private String err() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("Should list valid and invalid scenarios, summarise and exit 1")
    void testMixed() {
        int before = StartedContexts.all().size();
        assertThat(validate()).isEqualTo(ExitCodes.FAILED);
        assertThat(StartedContexts.all()).as("validate starts no Spring application, so no web server")
                .hasSize(before);
        assertThat(out()).contains("✔ good.yaml", "✖ bad.yaml — ", "no.such.step",
                "2 tests: 1 valid, 1 invalid");
    }

    @Test
    @DisplayName("Should validate against the workspace's function library, and stop at a file that does not compile")
    void testFunctionLibrary() throws Exception {
        Files.delete(ws.resolve("scenarios/bad.yaml"));
        Files.createDirectories(ws.resolve("functions"));
        Files.writeString(ws.resolve("functions/naming.js"), "function loginName(a, b) { return a + b; }\n");
        Files.writeString(ws.resolve("scenarios/rebinds.yaml"), """
                name: rebinds
                steps:
                  - set:
                      loginName: "js:{ loginName('a', 'b') }"
                """);
        assertThat(validate("--scenario", "rebinds.yaml")).isEqualTo(ExitCodes.FAILED);
        assertThat(out()).contains("loginName", "functions folder");

        Files.writeString(ws.resolve("functions/broken.js"), "function broken( {\n");
        outBytes.reset();
        assertThat(validate()).isEqualTo(ExitCodes.CANNOT_START);
        assertThat(err()).contains("broken.js", "does not compile");
    }

    @Test
    @DisplayName("Should print the summary and validator message in Spanish with --locale es")
    void testSpanish() {
        assertThat(validate("--locale", "es")).isEqualTo(ExitCodes.FAILED);
        assertThat(out()).contains("2 pruebas: 1 válidas, 1 no válidas", "✖ bad.yaml — ");
        assertThat(out()).doesNotContain("unknown step type");
    }

    @Test
    @DisplayName("Should not print a password from a malformed YAML line, in English or Spanish")
    void testParseErrorDoesNotPrintPassword() throws Exception {
        String password = "s3cret-probe";
        Files.writeString(ws.resolve("scenarios/broken.yaml"),
                "name: broken\nsteps:\n  - ldap.create:\n      dn: cn=a,o=lab\n      userPassword: \"" + password + "\n");
        assertThat(validate("--scenario", "broken.yaml")).isEqualTo(ExitCodes.FAILED);
        assertThat(out()).contains("✖ broken.yaml — ", "could not parse YAML at line ").doesNotContain(password);
        outBytes.reset();
        validate("--scenario", "broken.yaml", "--locale", "es");
        assertThat(out()).contains("no se pudo interpretar el YAML").doesNotContain(password);
    }

    @Test
    @DisplayName("Should reject a scenario that is not UTF-8, as idmtest run does")
    void testRejectsNonUtf8() throws Exception {
        Files.write(ws.resolve("scenarios/latin1.yaml"),
                "name: descripci\u00f3n\nsteps:\n  - ldap.delete:\n      dn: x\n".getBytes(StandardCharsets.ISO_8859_1));
        assertThat(validate("--scenario", "latin1.yaml")).isEqualTo(ExitCodes.FAILED);
        assertThat(out()).contains("✖ latin1.yaml — ");
    }

    @Test
    @DisplayName("Should mask a password value a validator message quotes")
    void testValidatorMessageIsMasked() throws Exception {
        String password = "s3cret-probe";
        Files.writeString(ws.resolve("scenarios/expr.yaml"), "name: expr\nsteps:\n  - ldap.create:\n"
                + "      dn: cn=a,o=lab\n      attributes:\n        userPassword: js:{ " + password + " + }\n");
        validate("--scenario", "expr.yaml");
        assertThat(out()).contains("✖ expr.yaml — ").doesNotContain(password);
    }

    @Test
    @DisplayName("Should validate only the selected scenario and exit 0")
    void testSelect() {
        assertThat(validate("--scenario", "good")).isEqualTo(ExitCodes.OK);
        assertThat(out()).contains("✔ good.yaml", "1 test: 1 valid, 0 invalid").doesNotContain("bad.yaml");
    }

    @Test
    @DisplayName("Should exit 2 when no scenario matches")
    void testNoMatch() {
        assertThat(validate("--scenario", "none*")).isEqualTo(ExitCodes.CANNOT_START);
        assertThat(err()).contains("no scenario matches 'none*'");
    }

    @Test
    @DisplayName("Should report an invalid glob without mentioning -Dscenario")
    void testInvalidGlob() {
        assertThat(validate("--scenario", "[abc")).isEqualTo(ExitCodes.CANNOT_START);
        assertThat(err()).contains("invalid --scenario pattern '[abc': ").doesNotContain("-Dscenario");
    }

    @Test
    @DisplayName("Should list a group setup problem once, validate the case that overrides the setup, and exit 1")
    void testGroupProblemsListedOnce() throws Exception {
        Files.writeString(ws.resolve("scenarios/group.yaml"), """
                name: Group with a bad setup
                setup:
                  - no.such.step:
                      dn: x
                tests:
                  - name: first
                    steps:
                      - ldap.delete:
                          dn: "cn=a,ou=users"
                  - name: second
                    steps:
                      - ldap.delete:
                          dn: "cn=b,ou=users"
                  - name: own setup
                    setup: []
                    steps:
                      - ldap.delete:
                          dn: "cn=c,ou=users"
                """);

        assertThat(validate("--scenario", "group.yaml")).isEqualTo(ExitCodes.FAILED);

        assertThat(out().lines().filter(line -> line.startsWith("✖ "))).singleElement().asString()
                .startsWith("✖ group.yaml — ").contains("no.such.step");
        assertThat(out().lines().filter(line -> line.startsWith("✔ ")))
                .containsExactly("✔ group.yaml › own setup");
        assertThat(out()).contains("3 tests: 1 valid, 2 invalid");
    }

    @Test
    @DisplayName("Should report a scenario file whose name contains # as invalid")
    void testHashInFileName() throws Exception {
        Files.writeString(ws.resolve("scenarios/a#b.yaml"), """
                name: Hash in the name
                steps:
                  - ldap.delete:
                      dn: "cn=a,ou=users"
                """);

        assertThat(validate()).isEqualTo(ExitCodes.FAILED);

        assertThat(out()).contains("a#b.yaml").contains("may not contain \"#\"");
    }

    @Test
    @DisplayName("Should count a group file with a broken structure once")
    void testValidateBrokenGroupCountsOnce() throws Exception {
        Files.writeString(ws.resolve("scenarios/twice.yaml"), """
                name: Twice the same case
                tests:
                  - name: same
                    steps:
                      - ldap.delete:
                          dn: "cn=a,ou=users"
                  - name: same
                    steps:
                      - ldap.delete:
                          dn: "cn=b,ou=users"
                """);

        assertThat(validate("--scenario", "twice.yaml")).isEqualTo(ExitCodes.FAILED);

        assertThat(out().lines().filter(line -> line.startsWith("✖ "))).singleElement().asString()
                .startsWith("✖ twice.yaml — ");
        assertThat(out()).doesNotContain("✔").contains("1 test: 0 valid, 1 invalid");
    }

    @Test
    @DisplayName("Should name the test case of an invalid case on its line, and validate the others")
    void testInvalidCaseNamed() throws Exception {
        Files.writeString(ws.resolve("scenarios/cases.yaml"), """
                name: One bad case
                tests:
                  - name: good one
                    steps:
                      - ldap.delete:
                          dn: "cn=a,ou=users"
                  - name: bad one
                    steps:
                      - no.such.step:
                          dn: x
                """);

        assertThat(validate("--scenario", "cases.yaml#*")).isEqualTo(ExitCodes.FAILED);

        assertThat(out()).contains("✔ cases.yaml › good one", "✖ cases.yaml › bad one — ",
                "2 tests: 1 valid, 1 invalid");
    }

    @Test
    @DisplayName("Should not list the problem of a test case that was not selected, and exit 0")
    void testUnselectedCaseProblemNotListed() throws Exception {
        Files.writeString(ws.resolve("scenarios/cases.yaml"), """
                name: One bad case
                tests:
                  - name: good one
                    steps:
                      - ldap.delete:
                          dn: "cn=a,ou=users"
                  - name: bad one
                    steps:
                      - no.such.step:
                          dn: x
                """);

        assertThat(validate("--scenario", "cases.yaml#good one")).as(out()).isEqualTo(ExitCodes.OK);

        assertThat(out()).doesNotContain("✖", "no.such.step")
                .contains("✔ cases.yaml › good one", "1 test: 1 valid, 0 invalid");
    }

    @Test
    @DisplayName("Should not list a group setup problem when only a case that overrides the setup is selected")
    void testGroupSetupProblemNotListedForOverridingCase() throws Exception {
        Files.writeString(ws.resolve("scenarios/group.yaml"), """
                name: Group with a bad setup
                setup:
                  - no.such.step:
                      dn: x
                tests:
                  - name: first
                    steps:
                      - ldap.delete:
                          dn: "cn=a,ou=users"
                  - name: own setup
                    setup: []
                    steps:
                      - ldap.delete:
                          dn: "cn=c,ou=users"
                """);

        assertThat(validate("--scenario", "group.yaml#own setup")).as(out()).isEqualTo(ExitCodes.OK);

        assertThat(out()).doesNotContain("✖", "no.such.step")
                .contains("✔ group.yaml › own setup", "1 test: 1 valid, 0 invalid");
    }

    @Test
    @DisplayName("Should exit 2 for a case pattern that matches no test case")
    void testNoCaseMatch() throws Exception {
        Files.writeString(ws.resolve("scenarios/cases.yaml"), """
                name: Cases
                tests:
                  - name: only
                    steps:
                      - ldap.delete:
                          dn: "cn=a,ou=users"
                """);

        assertThat(validate("--scenario", "cases.yaml#other")).isEqualTo(ExitCodes.CANNOT_START);
        assertThat(err()).contains("no scenario matches 'cases.yaml#other'");
    }

    @Test
    @DisplayName("Should exit 2 for a profile without a settings file")
    void testMissingProfile() {
        assertThat(validate("--profile", "lab")).isEqualTo(ExitCodes.CANNOT_START);
        assertThat(err()).contains("no settings for profile 'lab': config/application-lab.yml not found");
    }

    @Test
    @DisplayName("Should exit 2 for an unsupported locale")
    void testBadLocale() {
        assertThat(validate("--locale", "fr")).isEqualTo(ExitCodes.CANNOT_START);
        assertThat(err()).contains("unsupported report locale 'fr'");
    }

    @Test
    @DisplayName("Should never connect to the systems a profile names")
    void testValidateNeverConnects() throws Exception {
        Files.delete(ws.resolve("scenarios/bad.yaml"));
        Files.createDirectories(ws.resolve("config"));
        Files.writeString(ws.resolve("config/application-lab.yml"), """
                idm:
                  test:
                    ldap:
                      url: ldap://192.0.2.1:389
                      base-dn: o=data
                      user-dn: cn=admin,o=data
                      password: x
                    databases:
                      main:
                        jdbc-url: jdbc:postgresql://192.0.2.1/x
                        username: u
                        password: p
                """);

        long start = System.nanoTime();
        assertThat(validate("--profile", "lab")).isEqualTo(ExitCodes.OK);

        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(5000);
    }
}
