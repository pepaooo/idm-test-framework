package com.idm.test.engine;

import com.idm.test.engine.i18n.Messages;
import com.idm.test.engine.model.Scenario;
import com.idm.test.engine.model.ScenarioDocument;
import com.idm.test.engine.model.ScenarioGroup;
import com.idm.test.engine.model.TestCaseSpec;
import com.idm.test.engine.model.WaitSpec;
import com.idm.test.engine.spi.Message;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

@DisplayName("ScenarioLoader")
class ScenarioLoaderTest {

    private static InputStream classpath(String name) {
        return ScenarioLoaderTest.class.getClassLoader().getResourceAsStream(name);
    }

    @Test
    @DisplayName("Should load name, description and fixtures")
    void testLoadsHeaderAndFixtures() throws Exception {
        Scenario scenario = ScenarioLoader.load(classpath("scenarios/minimal.yaml"), "minimal.yaml");

        assertThat(scenario.name()).isEqualTo("Minimal scenario");
        assertThat(scenario.description()).isEqualTo("One fixture and two steps");
        assertThat(scenario.fixtures()).containsKey("user");
        assertThat(scenario.fixtures().get("user").generate()).isEqualTo("random-user");
        assertThat(scenario.fixtures().get("user").values())
                .containsEntry("department", "Engineering");
    }

    @Test
    @DisplayName("Should turn each single-key step map into a typed StepSpec, in order")
    void testLoadsStepsInOrder() throws Exception {
        Scenario scenario = ScenarioLoader.load(classpath("scenarios/minimal.yaml"), "minimal.yaml");

        assertThat(scenario.steps()).hasSize(2);
        assertThat(scenario.steps().get(0).type()).isEqualTo("ldap.create");
        assertThat(scenario.steps().get(0).params())
                .containsEntry("dn", "cn=${user.userId},ou=users")
                .containsKey("attributes");
        assertThat(scenario.steps().get(1).type()).isEqualTo("ldap.verify");
    }

    @Test
    @DisplayName("Should reject a step that is not a single-key map")
    void testRejectsMalformedStep() {
        String yaml = """
                name: Broken
                steps:
                  - ldap.create:
                      dn: "cn=x,ou=users"
                    ldap.verify:
                      dn: "cn=x,ou=users"
                """;

        assertThatThrownBy(() -> ScenarioLoader.load(stream(yaml), "broken.yaml"))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("broken.yaml")
                .hasMessageContaining("exactly one step type");
    }

    @Test
    @DisplayName("Should reject a fixture with scalar 'values' instead of a map")
    void testRejectsFixtureWithScalarValues() {
        String yaml = """
                name: BadFixture
                fixtures:
                  user:
                    generate: random-user
                    values: department
                """;

        assertThatThrownBy(() -> ScenarioLoader.load(stream(yaml), "bad-fixture.yaml"))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("bad-fixture.yaml")
                .hasMessageContaining("'values' must be a map");
    }

    @Test
    @DisplayName("Should reject a step with scalar parameters instead of a map")
    void testRejectsStepWithScalarParams() {
        String yaml = """
                name: BadStep
                steps:
                  - ldap.noop: "just a string"
                """;

        assertThatThrownBy(() -> ScenarioLoader.load(stream(yaml), "bad-step.yaml"))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("bad-step.yaml")
                .hasMessageContaining("parameters must be a map");
    }

    @Test
    @DisplayName("Should report the source file when the YAML itself is malformed")
    void testRejectsMalformedYaml() {
        assertThatThrownBy(() -> ScenarioLoader.load(stream("name: [unclosed"), "bad.yaml"))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("bad.yaml");
    }

    @Test
    @DisplayName("Should refuse a scenario file whose path contains #")
    void testHashInPathRejected() {
        String yaml = "name: x\nsteps:\n  - ldap.verify: {dn: cn=a}\n";
        for (String source : List.of("a#b.yaml", "x#y/app.yaml")) {
            ValidationException e = catchThrowableOfType(ValidationException.class,
                    () -> ScenarioLoader.loadDocument(stream(yaml), source));
            assertThat(((Message) e.detail().args().getLast()).key()).isEqualTo("validation.load.hashInName");
            assertThat(e.getMessage()).contains(source).contains("may not contain \"#\"");
            assertThat(Messages.render(e.detail(), Locale.forLanguageTag("es"))).contains("no puede contener \"#\"");
        }
    }

    @Test
    @DisplayName("Should close the stream when it refuses a path with #")
    void testHashCheckClosesStream() {
        boolean[] closed = {false};
        java.io.InputStream in = new java.io.ByteArrayInputStream("name: x\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
            @Override
            public void close() {
                closed[0] = true;
            }
        };
        assertThatThrownBy(() -> ScenarioLoader.loadDocument(in, "a#b.yaml")).isInstanceOf(ValidationException.class);
        assertThat(closed[0]).isTrue();

        ValidationException e = catchThrowableOfType(ValidationException.class,
                () -> ScenarioLoader.loadDocument(null, "a#b.yaml"));
        assertThat(((Message) e.detail().args().getLast()).key()).isEqualTo("validation.load.hashInName");
    }

    private static final String PASSWORD = "s3cret-probe";

    @Test
    @DisplayName("Should name the line and column of a YAML error and never quote the line")
    void testParseErrorDoesNotQuoteLine() {
        String block = "name: x\nsteps:\n  - ldap.create:\n      dn: cn=a,o=lab\n      userPassword: \"" + PASSWORD + "\n";
        String flow = "name: x\nsteps:\n  - ldap.create: {dn: a, attributes: {userPassword: \"" + PASSWORD + "}}\n";
        for (String yaml : List.of(block, flow)) {
            ValidationException e = catchThrowableOfType(ValidationException.class,
                    () -> ScenarioLoader.load(stream(yaml), "x.yaml"));
            assertThat(e.getCause()).isNull();
            assertThat(e.getMessage()).startsWith("x.yaml: could not parse YAML at line ").doesNotContain("\n");
            Message inner = (Message) e.detail().args().getLast();
            assertThat(inner.key()).isEqualTo("validation.load.parse");
            assertThat(inner.args().get(1)).isInstanceOf(Integer.class);
            StringWriter trace = new StringWriter();
            e.printStackTrace(new PrintWriter(trace));
            assertThat(trace.toString()).doesNotContain(PASSWORD);
            assertThat(Messages.render(e.detail(), Locale.forLanguageTag("es"))).doesNotContain(PASSWORD);
        }
    }

    @Test
    @DisplayName("Should leave out the pieces of a value the YAML parser's problem text quotes")
    void testParseErrorDoesNotQuoteValuePieces() {
        Map<String, String> leaks = Map.of(
                "userPassword: !Passw0rd!2024", "Passw0rd",
                "userPassword: \"Corp\\user2024\"", "ser2",
                "userPassword: \"P\\Uassword12\"", "assword1");
        leaks.forEach((line, piece) -> {
            String yaml = "name: x\nsteps:\n  - ldap.create:\n      dn: cn=a,o=lab\n      " + line + "\n";
            ValidationException e = catchThrowableOfType(ValidationException.class,
                    () -> ScenarioLoader.load(stream(yaml), "x.yaml"));
            assertThat(e).as("%s is not valid YAML", line).isNotNull();
            assertThat(e.getMessage()).as(line).startsWith("x.yaml: could not parse YAML")
                    .doesNotContain(piece).doesNotContain("\n");
        });
    }

    @Test
    @DisplayName("Should keep the YAML parser's fixed wording: a token name, or a TAB used for indentation")
    void testParseErrorKeepsFixedWording() {
        ValidationException tab = catchThrowableOfType(ValidationException.class,
                () -> ScenarioLoader.load(stream("name: x\nsteps:\n\t- ldap.delete: {dn: a}\n"), "x.yaml"));
        assertThat(tab.getMessage()).contains("found character '\\t(TAB)' that cannot start any token");
        ValidationException token = catchThrowableOfType(ValidationException.class,
                () -> ScenarioLoader.load(stream("name: x\nsteps:\n  - a: 1\n b: 2\n"), "x.yaml"));
        assertThat(token.getMessage()).containsPattern("but found '(<[a-z ]+>|[-,{}\\[\\]?#:])'");
    }

    @Test
    @DisplayName("Should give Jackson's message alone when the YAML parser has no position")
    void testNonMapRootParseError() {
        ValidationException e = catchThrowableOfType(ValidationException.class,
                () -> ScenarioLoader.load(stream("- a\n- b\n"), "list.yaml"));
        assertThat(e.getCause()).isNull();
        assertThat(e.getMessage()).contains("could not parse YAML").doesNotContain("Source:").doesNotContain("\n");
    }

    @Test
    @DisplayName("Should default an absent fixtures or steps section to empty")
    void testDefaultsEmptySections() throws Exception {
        Scenario scenario = ScenarioLoader.load(stream("name: Bare"), "bare.yaml");

        assertThat(scenario.fixtures()).isEmpty();
        assertThat(scenario.steps()).isEmpty();
    }

    @Test
    @DisplayName("WaitSpec should read an explicit timeout and poll interval")
    void testWaitSpecExplicit() {
        WaitSpec wait = WaitSpec.parse(
                Map.of("timeout", "5m", "poll", "10s"),
                Duration.ofSeconds(30), Duration.ofSeconds(2));

        assertThat(wait.timeout()).isEqualTo(Duration.ofMinutes(5));
        assertThat(wait.poll()).isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    @DisplayName("WaitSpec should fall back to supplied defaults for 'wait: true'")
    void testWaitSpecTrueUsesDefaults() {
        WaitSpec wait = WaitSpec.parse(Boolean.TRUE, Duration.ofSeconds(30), Duration.ofSeconds(2));

        assertThat(wait.timeout()).isEqualTo(Duration.ofSeconds(30));
        assertThat(wait.poll()).isEqualTo(Duration.ofSeconds(2));
    }

    @Test
    @DisplayName("WaitSpec should be null when no wait is declared")
    void testWaitSpecAbsent() {
        assertThat(WaitSpec.parse(null, Duration.ofSeconds(30), Duration.ofSeconds(2))).isNull();
    }

    private static InputStream stream(String yaml) {
        return new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8));
    }

    private static InputStream yaml(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("Should load a cleanup block after the steps")
    void testLoadsCleanup() {
        Scenario scenario = ScenarioLoader.load(yaml("""
                name: With cleanup
                steps:
                  - ldap.create:
                      dn: cn=x
                cleanup:
                  - ldap.delete:
                      dn: cn=x
                """), "c.yaml");

        assertThat(scenario.cleanup()).singleElement().satisfies(entry -> {
            assertThat(entry.type()).isEqualTo("ldap.delete");
            assertThat(entry.params()).containsEntry("dn", "cn=x");
        });
    }

    @Test
    @DisplayName("Should default to an empty cleanup block")
    void testCleanupDefaultsToEmpty() {
        Scenario scenario = ScenarioLoader.load(yaml("""
                name: No cleanup
                steps:
                  - ldap.create:
                      dn: cn=x
                """), "c.yaml");

        assertThat(scenario.cleanup()).isEmpty();
    }

    @Test
    @DisplayName("Should reject a cleanup block that is not a list, naming the section")
    void testRejectsNonListCleanup() {
        assertThatThrownBy(() -> ScenarioLoader.load(yaml("""
                name: Bad cleanup
                steps:
                  - ldap.create:
                      dn: cn=x
                cleanup: nope
                """), "c.yaml"))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("'cleanup' must be a list");
    }

    @Test
    @DisplayName("Should reject a cleanup entry that is not a single-key map")
    void testRejectsCleanupEntryThatIsNotAMap() {
        assertThatThrownBy(() -> ScenarioLoader.load(yaml("""
                name: Bad cleanup entry
                steps:
                  - ldap.create:
                      dn: cn=x
                cleanup:
                  - just-a-string
                """), "c.yaml"))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("cleanup entry 1 must be a map");
    }

    @Test
    @DisplayName("Should reject a cleanup entry whose parameters are a scalar")
    void testRejectsCleanupEntryWithScalarParams() {
        assertThatThrownBy(() -> ScenarioLoader.load(yaml("""
                name: Bad cleanup params
                steps:
                  - ldap.create:
                      dn: cn=x
                cleanup:
                  - ldap.delete: nope
                """), "c.yaml"))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("cleanup entry 1 (ldap.delete)")
                .hasMessageContaining("parameters must be a map");
    }

    @Test
    @DisplayName("Should type YAML scalars in step parameters by YAML 1.2 rules")
    void testScalarTyping() {
        Scenario scenario = ScenarioLoader.load(stream("""
                name: Scalars
                steps:
                  - t.step:
                      t: true
                      f: false
                      yesWord: yes
                      noWord: no
                      onWord: on
                      offWord: off
                      nul: null
                      tilde: ~
                      empty:
                      int: 42
                      neg: -7
                      big: 12345678901234567890
                      flt: 1.5
                      exp: 1.0e3
                      octal: 0755
                      hex: 0x1F
                      date: 2026-01-01
                      quoted: "42"
                      str: hello
                      capTrue: True
                      upTrue: TRUE
                      capFalse: False
                      upFalse: FALSE
                      capNull: Null
                      upNull: NULL
                      plus: +1
                      dot: .5
                      underscore: 1_000
                      binary: 0b101
                      leadingZero: 007
                      negOctal: -0755
                """), "scalars.yaml");

        Map<String, Object> p = scenario.steps().get(0).params();
        assertThat(p.get("t")).isEqualTo(Boolean.TRUE);
        assertThat(p.get("f")).isEqualTo(Boolean.FALSE);
        // Under Jackson 2 (YAML 1.1) yes/no/on/off were booleans, ~ was null and 0755/0x1F were numbers;
        // ITF-45 deliberately accepts YAML 1.2, where they stay as text.
        assertThat(p.get("yesWord")).isEqualTo("yes");
        assertThat(p.get("noWord")).isEqualTo("no");
        assertThat(p.get("onWord")).isEqualTo("on");
        assertThat(p.get("offWord")).isEqualTo("off");
        assertThat(p).containsEntry("nul", null).containsEntry("empty", null);
        assertThat(p.get("tilde")).isEqualTo("~");
        assertThat(p.get("int")).isEqualTo(42);
        assertThat(p.get("neg")).isEqualTo(-7);
        assertThat(p.get("big")).isEqualTo(new java.math.BigInteger("12345678901234567890"));
        assertThat(p.get("flt")).isEqualTo(1.5);
        assertThat(p.get("exp")).isEqualTo(1000.0);
        assertThat(p.get("octal")).isEqualTo("0755");
        assertThat(p.get("hex")).isEqualTo("0x1F");
        assertThat(p.get("date")).isEqualTo("2026-01-01");
        assertThat(p.get("quoted")).isEqualTo("42");
        assertThat(p.get("str")).isEqualTo("hello");
        // Jackson 3 types only lower-case true/false/null and plain decimal numbers; the rest is text.
        assertThat(p.get("capTrue")).isEqualTo("True");
        assertThat(p.get("upTrue")).isEqualTo("TRUE");
        assertThat(p.get("capFalse")).isEqualTo("False");
        assertThat(p.get("upFalse")).isEqualTo("FALSE");
        assertThat(p.get("capNull")).isEqualTo("Null");
        assertThat(p.get("upNull")).isEqualTo("NULL");
        assertThat(p.get("plus")).isEqualTo("+1");
        assertThat(p.get("dot")).isEqualTo(".5");
        assertThat(p.get("underscore")).isEqualTo("1_000");
        assertThat(p.get("binary")).isEqualTo("0b101");
        assertThat(p.get("leadingZero")).isEqualTo("007");
        assertThat(p.get("negOctal")).isEqualTo("-0755");
        assertThat(p.keySet()).containsExactly("t", "f", "yesWord", "noWord", "onWord", "offWord", "nul",
                "tilde", "empty", "int", "neg", "big", "flt", "exp", "octal", "hex", "date", "quoted", "str",
                "capTrue", "upTrue", "capFalse", "upFalse", "capNull", "upNull", "plus", "dot", "underscore",
                "binary", "leadingZero", "negOctal");
    }

    @Test
    @DisplayName("Should load the first document of a multi-document YAML file")
    void testMultiDocumentLoadsFirst() {
        Scenario scenario = ScenarioLoader.load(stream("name: First\n---\nname: Second\n"), "multi.yaml");

        assertThat(scenario.name()).isEqualTo("First");
    }

    private static InputStream text(String yaml) {
        return new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8));
    }

    private static String spanish(Throwable e) {
        return Messages.render(((ValidationException) e).detail(), Locale.of("es"));
    }

    @Test
    @DisplayName("Load failures read in Spanish, with the file and step frame, English unchanged")
    void testLoadFailuresRenderInSpanish() {
        assertThatThrownBy(() -> ScenarioLoader.load(text("null\n"), "e.yaml"))
                .hasMessage("e.yaml: file is empty")
                .satisfies(e -> assertThat(spanish(e)).isEqualTo("e.yaml: el archivo está vacío"));
        assertThatThrownBy(() -> ScenarioLoader.load(text("name: X\nsteps:\n  - ldap.create: 5\n"), "p.yaml"))
                .hasMessage("p.yaml, step 1 (ldap.create): parameters must be a map, not a Integer")
                .satisfies(e -> assertThat(spanish(e))
                        .isEqualTo("p.yaml, paso 1 (ldap.create): los parámetros deben ser un mapa, no un Integer"));
        assertThatThrownBy(() -> ScenarioLoader.load(text("name: X\ncleanup:\n  - ldap.delete: 5\n"), "c.yaml"))
                .hasMessage("c.yaml: cleanup entry 1 (ldap.delete): parameters must be a map, not a Integer")
                .satisfies(e -> assertThat(spanish(e))
                        .isEqualTo("c.yaml: entrada de limpieza 1 (ldap.delete): los parámetros deben ser un mapa, no un Integer"));
    }

    @Test
    @DisplayName("A fixture's password: must be a map (ITF-78)")
    void testRejectsFixturePasswordNotMap() {
        assertThatThrownBy(() -> ScenarioLoader.load(stream("""
                name: t
                fixtures:
                  user:
                    generate: random-user
                    password: "x"
                steps:
                  - ldap.delete: { dn: "cn=x" }
                """), "p.yaml"))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("fixture 'user'")
                .hasMessageContaining("password");
    }

    @Test
    @DisplayName("A fixture's password: map is read into the spec (ITF-78)")
    void testReadsFixturePassword() {
        Scenario scenario = ScenarioLoader.load(stream("""
                name: t
                fixtures:
                  user:
                    generate: random-user
                    password: { policy: usermgmt, length: 14 }
                steps:
                  - ldap.delete: { dn: "cn=x" }
                """), "p.yaml");
        assertThat(scenario.fixtures().get("user").password()).containsEntry("policy", "usermgmt").containsEntry("length", 14);
    }

    private static final String GROUP = """
            name: Group
            description: shared
            fixtures:
              user:
                generate: random-user
            setup:
              - ldap.create: { dn: "cn=a" }
              - ldap.verify: { dn: "cn=a" }
            cleanup:
              - ldap.delete: { dn: "cn=a" }
            tests:
              - name: first
                steps:
                  - ldap.verify: { dn: "cn=a" }
              - name: second
                setup: []
                steps:
                  - ldap.verify: { dn: "cn=b" }
              - name: third
                description: third one
                cleanup:
                  - ldap.delete: { dn: "cn=c" }
                steps:
                  - ldap.verify: { dn: "cn=c" }
            """;

    private static ValidationException groupError(String yaml) {
        return catchThrowableOfType(ValidationException.class,
                () -> ScenarioLoader.loadDocument(stream(yaml), "g.yaml"));
    }

    private static Message problem(ValidationException e) {
        return (Message) e.detail().args().getLast();
    }

    @Test
    @DisplayName("loadDocument gives Single with the same scenario as load for a single file")
    void testLoadDocumentSingleFile() {
        Scenario expected = ScenarioLoader.load(classpath("scenarios/minimal.yaml"), "minimal.yaml");
        ScenarioDocument document = ScenarioLoader.loadDocument(classpath("scenarios/minimal.yaml"), "minimal.yaml");

        assertThat(document).isEqualTo(new ScenarioDocument.Single(expected));
    }

    @Test
    @DisplayName("loadDocument reads a group with shared sections and tests in file order")
    void testLoadDocumentGroup() {
        ScenarioDocument document = ScenarioLoader.loadDocument(stream(GROUP), "g.yaml");

        ScenarioGroup group = (ScenarioGroup) document;
        assertThat(group.name()).isEqualTo("Group");
        assertThat(group.description()).isEqualTo("shared");
        assertThat(group.fixtures()).containsKey("user");
        assertThat(group.setup()).hasSize(2);
        assertThat(group.cleanup()).hasSize(1);
        assertThat(group.tests()).extracting(TestCaseSpec::name).containsExactly("first", "second", "third");
        assertThat(group.tests().get(0).setup()).isNull();
        assertThat(group.tests().get(1).setup()).isEmpty();
        assertThat(group.tests().get(2).cleanup()).hasSize(1);
        assertThat(group.tests().get(2).description()).isEqualTo("third one");
        assertThat(group.tests().get(0).steps()).hasSize(1);
    }

    @Test
    @DisplayName("A group without setup or cleanup has empty lists, not null")
    void testGroupWithoutSetupHasEmptyLists() {
        ScenarioGroup group = (ScenarioGroup) ScenarioLoader.loadDocument(stream("""
                name: g
                tests:
                  - name: a
                    steps:
                      - ldap.verify: { dn: "cn=a" }
                """), "g.yaml");

        assertThat(group.setup()).isEmpty();
        assertThat(group.cleanup()).isEmpty();
        assertThat(group.fixtures()).isEmpty();
    }

    @Test
    @DisplayName("Should name each group structure error by its message key")
    void testGroupStructureErrors() {
        String step = "steps:\n      - ldap.verify: { dn: \"cn=a\" }\n";
        assertThat(problem(groupError("name: g\nsteps:\n  - ldap.verify: { dn: x }\ntests:\n  - name: a\n    " + step))
                .key()).isEqualTo("validation.load.stepsAndTests");
        assertThat(problem(groupError("name: g\ntests: nope\n")).key()).isEqualTo("validation.load.testsNotList");
        assertThat(problem(groupError("name: g\ntests: []\n")).key()).isEqualTo("validation.load.testsEmpty");

        Message notMap = problem(groupError("name: g\ntests:\n  - name: a\n    " + step + "  - just text\n"));
        assertThat(notMap.key()).isEqualTo("validation.load.testNotMap");
        assertThat(notMap.args()).containsExactly(2);

        Message noName = problem(groupError("name: g\ntests:\n  - name: \" \"\n    " + step));
        assertThat(noName.key()).isEqualTo("validation.load.testNameRequired");
        assertThat(noName.args()).containsExactly(1);
        assertThat(problem(groupError("name: g\ntests:\n  - " + step)).key())
                .isEqualTo("validation.load.testNameRequired");

        Message duplicate = problem(groupError(
                "name: g\ntests:\n  - name: a\n    " + step + "  - name: a\n    " + step));
        assertThat(duplicate.key()).isEqualTo("validation.load.testNameDuplicate");
        assertThat(duplicate.args()).containsExactly("a");

        assertThat(problem(groupError("name: g\ntests:\n  - name: \"a#b\"\n    " + step)).key())
                .isEqualTo("validation.load.testNameInvalid");
        assertThat(problem(groupError("name: g\ntests:\n  - name: \"a\\nb\"\n    " + step)).key())
                .isEqualTo("validation.load.testNameInvalid");

        Message unknown = problem(groupError("name: g\ntests:\n  - name: a\n    colour: red\n    " + step));
        assertThat(unknown.key()).isEqualTo("validation.load.testUnknownKey");
        assertThat(unknown.args()).containsExactly("a", "colour");

        Message topLevel = problem(groupError("name: g\nowner: me\ntests:\n  - name: a\n    " + step));
        assertThat(topLevel.key()).isEqualTo("validation.load.groupUnknownKey");
        assertThat(topLevel.args()).containsExactly("owner");
    }

    private static final String CASE_OK = "  - name: a\n    steps:\n      - ldap.verify: { dn: \"cn=a\" }\n";

    @Test
    @DisplayName("A misshapen entry in a test case names the case and its part (ITF-79)")
    void testGroupCaseShapeErrorsNameTheCase() {
        ValidationException steps = groupError("name: g\ntests:\n" + CASE_OK
                + "  - name: b\n    steps:\n      - ldap.verify: { dn: x }\n      - just text\n");
        assertThat(steps).hasMessage("g.yaml, test case \"b\", steps step 2: must be a map with exactly one "
                + "step type, for example '- ldap.create:'");
        assertThat(spanish(steps)).isEqualTo("g.yaml, caso de prueba \"b\", pasos, paso 2: debe ser un mapa con "
                + "exactamente un tipo de paso, por ejemplo '- ldap.create:'");
        assertThat(steps.where()).get().satisfies(where -> {
            assertThat(where.section()).isEqualTo(ValidationException.Section.STEP);
            assertThat(where.index()).isEqualTo(1);
        });

        ValidationException setup = groupError("name: g\ntests:\n"
                + "  - name: b\n    setup:\n      - just text\n    steps:\n      - ldap.verify: { dn: x }\n");
        assertThat(setup).hasMessageStartingWith("g.yaml, test case \"b\", setup step 1: must be a map");

        ValidationException cleanup = groupError("name: g\ntests:\n"
                + "  - name: b\n    steps:\n      - ldap.verify: { dn: x }\n    cleanup:\n      - ldap.delete: 5\n");
        assertThat(cleanup).hasMessage("g.yaml, test case \"b\", cleanup step 1 (ldap.delete): "
                + "parameters must be a map, not a Integer");
        assertThat(cleanup.where()).get().extracting(ValidationException.Where::section)
                .isEqualTo(ValidationException.Section.CLEANUP);

        ValidationException params = groupError("name: g\ntests:\n"
                + "  - name: b\n    steps:\n      - ldap.verify: 5\n");
        assertThat(params).hasMessage("g.yaml, test case \"b\", steps step 1 (ldap.verify): "
                + "parameters must be a map, not a Integer");
    }

    @Test
    @DisplayName("A misshapen entry in the group setup or cleanup names the group part (ITF-79)")
    void testGroupShapeErrorsNameTheGroupPart() {
        ValidationException setup = groupError("name: g\nsetup:\n  - ldap.create: { dn: x }\n  - [a, b]\ntests:\n"
                + CASE_OK);
        assertThat(setup).hasMessage("g.yaml, group setup step 2: must be a map with exactly one step type, "
                + "for example '- ldap.create:'");
        assertThat(spanish(setup)).isEqualTo("g.yaml, preparación del grupo, paso 2: debe ser un mapa con "
                + "exactamente un tipo de paso, por ejemplo '- ldap.create:'");

        ValidationException setupParams = groupError("name: g\nsetup:\n  - ldap.create: 5\ntests:\n" + CASE_OK);
        assertThat(setupParams).hasMessage("g.yaml, group setup step 1 (ldap.create): "
                + "parameters must be a map, not a Integer");

        ValidationException cleanup = groupError("name: g\ncleanup:\n  - just text\ntests:\n" + CASE_OK);
        assertThat(cleanup).hasMessage("g.yaml, group cleanup entry 1: must be a map with exactly one step type, "
                + "for example '- ldap.create:'");
        assertThat(spanish(cleanup)).isEqualTo("g.yaml, entrada de limpieza del grupo 1: debe ser un mapa con "
                + "exactamente un tipo de paso, por ejemplo '- ldap.create:'");

        ValidationException cleanupParams = groupError("name: g\ncleanup:\n  - ldap.delete: 5\ntests:\n" + CASE_OK);
        assertThat(cleanupParams).hasMessage("g.yaml, group cleanup entry 1 (ldap.delete): "
                + "parameters must be a map, not a Integer");
    }

    @Test
    @DisplayName("A single-test file keeps its shape messages (ITF-79)")
    void testSingleFileShapeMessagesUnchanged() {
        assertThatThrownBy(() -> ScenarioLoader.load(text("name: X\nsteps:\n  - just text\n"), "s.yaml"))
                .hasMessage("s.yaml: step 1 must be a map with exactly one step type, for example '- ldap.create:'");
        assertThatThrownBy(() -> ScenarioLoader.load(text("name: X\ncleanup:\n  - just text\n"), "s.yaml"))
                .hasMessage("s.yaml: cleanup entry 1 must be a map with exactly one step type, "
                        + "for example '- ldap.create:'");
    }

    @Test
    @DisplayName("A test case's setup: with no value means no setup, like [] (ITF-79)")
    void testCaseNullSetupMeansNoSetup() {
        ScenarioGroup group = (ScenarioGroup) ScenarioLoader.loadDocument(stream("""
                name: g
                setup:
                  - ldap.create: { dn: "cn=a" }
                tests:
                  - name: empty
                    setup:
                    steps:
                      - ldap.verify: { dn: "cn=a" }
                  - name: inherits
                    steps:
                      - ldap.verify: { dn: "cn=a" }
                """), "g.yaml");

        assertThat(group.tests().get(0).setup()).isNotNull().isEmpty();
        assertThat(group.tests().get(1).setup()).isNull();
    }

    @Test
    @DisplayName("load refuses a group file")
    void testLoadRefusesGroup() {
        ValidationException e = catchThrowableOfType(ValidationException.class,
                () -> ScenarioLoader.load(stream(GROUP), "g.yaml"));

        assertThat(problem(e).key()).isEqualTo("validation.load.isGroup");
    }
}
