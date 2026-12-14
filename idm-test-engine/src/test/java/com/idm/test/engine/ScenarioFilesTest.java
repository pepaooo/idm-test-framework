package com.idm.test.engine;

import com.idm.test.engine.i18n.Messages;
import com.idm.test.engine.model.FixtureSpec;
import com.idm.test.engine.model.ScenarioFile;
import com.idm.test.engine.model.StepSpec;
import com.idm.test.engine.model.TestCase;
import com.idm.test.engine.spi.Message;
import com.idm.test.engine.spi.StepOutcome;
import com.idm.test.engine.spi.StepType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("ScenarioFiles")
class ScenarioFilesTest {

    private static final StepType CREATE = action("ldap.create");
    private static final StepType DELETE = action("ldap.delete");

    private static final StepType VERIFY = new StepType() {
        public String name() { return "ldap.verify"; }
        public boolean retryable() { return true; }
        public Set<String> requiredParams() { return Set.of("dn"); }
        public StepOutcome execute(Map<String, Object> params, boolean captureRequested) { return StepOutcome.success("ok"); }
    };

    private static StepType action(String name) {
        return new StepType() {
            public String name() { return name; }
            public Set<String> requiredParams() { return Set.of("dn"); }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) { return StepOutcome.success("ok"); }
        };
    }

    private final ScenarioValidator validator = new ScenarioValidator(
            Map.of("ldap.create", CREATE, "ldap.delete", DELETE, "ldap.verify", VERIFY),
            Set.of("random-user"));

    private ScenarioFile read(String yaml) {
        return ScenarioFiles.read(new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)), "g.yaml", validator);
    }

    private static TestCase byName(ScenarioFile file, String name) {
        return file.cases().stream().filter(c -> name.equals(c.name())).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("Should make a file whose path contains # a problem of the whole file")
    void testHashInPathIsFileProblem() {
        ScenarioFile file = ScenarioFiles.read(new ByteArrayInputStream("""
                name: g
                tests:
                  - name: create
                    steps:
                      - ldap.verify: { dn: "cn=a" }
                """.getBytes(StandardCharsets.UTF_8)), "g#1.yaml", validator);

        assertThat(file.cases()).isEmpty();
        assertThat(file.problems()).singleElement()
                .satisfies(problem -> assertThat(((Message) problem.detail().args().getLast()).key())
                        .isEqualTo("validation.load.hashInName"));
    }

    @Test
    @DisplayName("Should give an invalid single-test file one case with no scenario, its problem, and no cleanup of its own")
    void testInvalidSingleFileCase() {
        ScenarioFile file = read("""
                name: single
                steps:
                  - no.such.step: { dn: "cn=a" }
                """);

        assertThat(file.cases()).singleElement().satisfies(only -> {
            assertThat(only.valid()).isFalse();
            assertThat(only.scenario()).isNull();
            assertThat(only.problem()).isNotNull();
            assertThat(only.caseCleanupSize()).isZero();
            assertThat(only.key()).isEqualTo("g.yaml");
        });
    }

    @Test
    @DisplayName("Should read a single-test file as one case keyed by the file name")
    void testSingleFileIsOneCase() {
        ScenarioFile file = read("""
                name: single
                steps:
                  - ldap.verify: { dn: "cn=a" }
                """);

        assertThat(file.group()).isNull();
        assertThat(file.problems()).isEmpty();
        assertThat(file.cases()).hasSize(1);
        TestCase only = file.cases().getFirst();
        assertThat(only.key()).isEqualTo("g.yaml");
        assertThat(only.label()).isEqualTo("g.yaml");
        assertThat(only.group()).isNull();
        assertThat(only.name()).isNull();
        assertThat(only.problem()).isNull();
        assertThat(only.valid()).isTrue();
        assertThat(only.scenario().name()).isEqualTo("single");
    }

    @Test
    @DisplayName("Should keep today's frame for a problem in a single-test file")
    void testSingleFileProblemKeepsFrame() {
        ScenarioFile file = read("""
                name: single
                steps:
                  - nope.step: { dn: "cn=a" }
                """);

        TestCase only = file.cases().getFirst();
        assertThat(only.valid()).isFalse();
        assertThat(only.problem().detail().key()).isEqualTo("validation.frame.step");
        assertThat(file.problems()).containsExactly(only.problem());
    }

    @Test
    @DisplayName("Should expand a case into group setup + steps, and case cleanup + group cleanup")
    void testExpansion() {
        ScenarioFile file = read("""
                name: grp
                description: group text
                fixtures:
                  user: { generate: random-user }
                setup:
                  - ldap.create: { dn: "cn=${user.userId}" }
                  - ldap.create: { dn: "cn=two" }
                cleanup:
                  - ldap.delete: { dn: "cn=${user.userId}" }
                tests:
                  - name: first
                    steps:
                      - ldap.verify: { dn: "cn=${user.userId}" }
                    cleanup:
                      - ldap.delete: { dn: "cn=two" }
                  - name: second
                    description: own text
                    steps:
                      - ldap.verify: { dn: "cn=b" }
                """);

        assertThat(file.group()).isEqualTo("grp");
        assertThat(file.problems()).isEmpty();
        TestCase first = byName(file, "first");
        assertThat(first.key()).isEqualTo("g.yaml#first");
        assertThat(first.label()).isEqualTo("g.yaml › first");
        assertThat(first.group()).isEqualTo("grp");
        assertThat(first.scenario().name()).isEqualTo("first");
        assertThat(first.scenario().description()).isEqualTo("group text");
        assertThat(first.scenario().steps()).extracting(StepSpec::type)
                .containsExactly("ldap.create", "ldap.create", "ldap.verify");
        assertThat(first.scenario().cleanup()).extracting(s -> s.params().get("dn"))
                .containsExactly("cn=two", "cn=${user.userId}");
        assertThat(first.setupSize()).isEqualTo(2);
        assertThat(first.caseCleanupSize()).isEqualTo(1);
        assertThat(first.scenario().fixtures()).containsKey("user");

        TestCase second = byName(file, "second");
        assertThat(second.scenario().description()).isEqualTo("own text");
        assertThat(second.caseCleanupSize()).isZero();
        assertThat(second.scenario().cleanup()).hasSize(1);
    }

    @Test
    @DisplayName("expand gives a case's effective scenario without validating it (ITF-79)")
    void testPublicExpand() {
        com.idm.test.engine.model.ScenarioGroup group = (com.idm.test.engine.model.ScenarioGroup)
                ScenarioLoader.loadDocument(new ByteArrayInputStream("""
                        name: g
                        description: shared
                        fixtures:
                          user: { generate: random-user, values: { ou: a } }
                          other: { generate: random-user }
                        setup:
                          - ldap.create: { dn: "cn=g" }
                        cleanup:
                          - ldap.delete: { dn: "cn=g" }
                        tests:
                          - name: inherits
                            fixtures:
                              user: { generate: nope }
                            steps:
                              - not.a.type: {}
                            cleanup:
                              - ldap.delete: { dn: "cn=c" }
                          - name: own
                            description: mine
                            setup: []
                            steps:
                              - ldap.verify: { dn: "cn=o" }
                        """.getBytes(StandardCharsets.UTF_8)), "g.yaml");

        com.idm.test.engine.model.Scenario inherits = ScenarioFiles.expand(group, group.tests().get(0));
        assertThat(inherits.name()).isEqualTo("inherits");
        assertThat(inherits.description()).isEqualTo("shared");
        assertThat(inherits.fixtures()).containsOnlyKeys("user", "other");
        assertThat(inherits.fixtures().get("user").generate()).isEqualTo("nope");
        assertThat(inherits.steps()).extracting(StepSpec::type).containsExactly("ldap.create", "not.a.type");
        assertThat(inherits.cleanup()).extracting(StepSpec::params)
                .containsExactly(Map.of("dn", "cn=c"), Map.of("dn", "cn=g"));

        com.idm.test.engine.model.Scenario own = ScenarioFiles.expand(group, group.tests().get(1));
        assertThat(own.description()).isEqualTo("mine");
        assertThat(own.steps()).extracting(StepSpec::type).containsExactly("ldap.verify");
        assertThat(own.cleanup()).extracting(StepSpec::type).containsExactly("ldap.delete");
    }

    @Test
    @DisplayName("Should let a case replace the group setup, or drop it with setup: []")
    void testSetupOverrideAndEmptySetup() {
        ScenarioFile file = read("""
                name: grp
                setup:
                  - ldap.create: { dn: "cn=group" }
                tests:
                  - name: override
                    setup:
                      - ldap.create: { dn: "cn=own" }
                    steps:
                      - ldap.verify: { dn: "cn=own" }
                  - name: none
                    setup: []
                    steps:
                      - ldap.verify: { dn: "cn=x" }
                """);

        TestCase override = byName(file, "override");
        assertThat(override.scenario().steps()).extracting(s -> s.params().get("dn"))
                .containsExactly("cn=own", "cn=own");
        assertThat(override.setupSize()).isEqualTo(1);
        TestCase none = byName(file, "none");
        assertThat(none.scenario().steps()).extracting(StepSpec::type).containsExactly("ldap.verify");
        assertThat(none.setupSize()).isZero();
    }

    @Test
    @DisplayName("Should replace a group fixture as a whole with a case fixture of the same name")
    void testCaseFixtureReplacesWhole() {
        ScenarioFile file = read("""
                name: grp
                fixtures:
                  user: { generate: random-user, values: { department: Sales } }
                  other: { values: { a: b } }
                tests:
                  - name: fixed
                    fixtures:
                      user: { values: { userId: jdoe } }
                    steps:
                      - ldap.verify: { dn: "cn=${user.userId},${other.a}" }
                """);

        TestCase fixed = byName(file, "fixed");
        assertThat(fixed.valid()).isTrue();
        assertThat(fixed.scenario().fixtures().get("user"))
                .isEqualTo(new FixtureSpec(null, Map.of("userId", "jdoe"), null));
        assertThat(fixed.scenario().fixtures()).containsOnlyKeys("user", "other");
    }

    @Test
    @DisplayName("Should check the group cleanup once, against the group setup's names, not per case")
    void testGroupCleanupNotRevalidatedPerCase() {
        ScenarioFile file = read("""
                name: grp
                setup:
                  - ldap.create: { dn: "cn=a", as: created }
                cleanup:
                  - ldap.delete: { dn: "${created}" }
                tests:
                  - name: inherits
                    steps:
                      - ldap.verify: { dn: "cn=a" }
                  - name: overrides
                    setup:
                      - ldap.create: { dn: "cn=b" }
                    steps:
                      - ldap.verify: { dn: "cn=b" }
                """);

        assertThat(file.problems()).isEmpty();
        assertThat(file.cases()).allMatch(TestCase::valid);
        assertThat(byName(file, "overrides").scenario().cleanup()).hasSize(1);
    }

    @Test
    @DisplayName("Should accept a group cleanup that uses a name the group setup binds with set:")
    void testGroupCleanupSeesSetBindings() {
        ScenarioFile file = read("""
                name: grp
                setup:
                  - set: { target: "cn=a", description: names the entry }
                cleanup:
                  - ldap.delete: { dn: "${target}" }
                tests:
                  - name: a
                    steps:
                      - ldap.verify: { dn: "${target}" }
                """);

        assertThat(file.problems()).isEmpty();
        assertThat(byName(file, "a").valid()).isTrue();
    }

    @Test
    @DisplayName("Should break the whole file, once, on a bad fixture of a fixtures-only group")
    void testBadGroupFixtureInFixtureOnlyGroup() {
        ScenarioFile file = read("""
                name: grp
                fixtures:
                  user: { generate: no-such-generator }
                tests:
                  - name: a
                    steps:
                      - ldap.verify: { dn: "cn=a" }
                  - name: b
                    steps:
                      - ldap.verify: { dn: "cn=b" }
                """);

        assertThat(file.cases()).isEmpty();
        assertThat(file.problems()).hasSize(1);
        Message detail = file.problems().getFirst().detail();
        assertThat(detail.key()).isEqualTo("validation.frame.file");
        assertThat(((Message) detail.args().get(1)).key()).isEqualTo("validation.fixture.unknownGenerator");
    }

    @Test
    @DisplayName("Should break the whole file on a bad group fixture, even when a case overrides the setup")
    void testBadGroupFixtureWithSetupAndOverride() {
        ScenarioFile file = read("""
                name: grp
                fixtures:
                  user: { generate: no-such-generator }
                setup:
                  - ldap.create: { dn: "cn=a" }
                tests:
                  - name: inherits
                    steps:
                      - ldap.verify: { dn: "cn=a" }
                  - name: overrides
                    setup:
                      - ldap.create: { dn: "cn=b" }
                    steps:
                      - ldap.verify: { dn: "cn=b" }
                """);

        assertThat(file.cases()).isEmpty();
        assertThat(file.problems()).hasSize(1);
        assertThat(file.problems().getFirst().detail().key()).isEqualTo("validation.frame.file");
    }

    @Test
    @DisplayName("Should name the case when its fixture breaks an inherited setup step")
    void testCaseBreaksInheritedSetup() {
        ScenarioFile file = read("""
                name: grp
                setup:
                  - ldap.create: { dn: "cn=a", as: created }
                tests:
                  - name: shadows
                    fixtures:
                      created: { values: { a: b } }
                    steps:
                      - ldap.verify: { dn: "cn=a" }
                  - name: fine
                    steps:
                      - ldap.verify: { dn: "cn=a" }
                  - name: also fine
                    steps:
                      - ldap.verify: { dn: "${created}" }
                """);

        TestCase shadows = byName(file, "shadows");
        assertThat(shadows.valid()).isFalse();
        Message detail = shadows.problem().detail();
        assertThat(detail.key()).isEqualTo("validation.frame.caseStep");
        assertThat(detail.args().subList(0, 5)).containsExactly(
                "g.yaml", "shadows", Message.of("validation.part.setup"), 1, "ldap.create");
        assertThat(byName(file, "fine").valid()).isTrue();
        assertThat(byName(file, "also fine").valid()).isTrue();
        assertThat(file.problems()).containsExactly(shadows.problem());
    }

    @Test
    @DisplayName("Should report a bad group cleanup once as a group problem")
    void testBadGroupCleanupReportedOnce() {
        ScenarioFile file = read("""
                name: grp
                cleanup:
                  - ldap.delete: { dn: "${missing}" }
                tests:
                  - name: a
                    steps:
                      - ldap.verify: { dn: "cn=a" }
                  - name: b
                    setup: []
                    steps:
                      - ldap.verify: { dn: "cn=b" }
                """);

        assertThat(file.problems()).hasSize(1);
        Message detail = file.problems().getFirst().detail();
        assertThat(detail.key()).isEqualTo("validation.frame.groupCleanup");
        assertThat(detail.args().subList(0, 3)).containsExactly("g.yaml", 1, "ldap.delete");
        assertThat(file.cases()).allMatch(c -> c.problem() == file.problems().getFirst());
    }

    @Test
    @DisplayName("Should fail only the case with a problem, and keep the others valid")
    void testOneBadCaseDoesNotBlockOthers() {
        ScenarioFile file = read("""
                name: grp
                tests:
                  - name: case 1
                    steps:
                      - ldap.verify: { dn: "cn=a" }
                  - name: case 2
                    steps:
                      - ldap.nope: { dn: "cn=b" }
                  - name: case 3
                    steps:
                      - ldap.verify: { dn: "cn=c" }
                """);

        assertThat(byName(file, "case 1").valid()).isTrue();
        assertThat(byName(file, "case 3").valid()).isTrue();
        assertThat(byName(file, "case 2").valid()).isFalse();
        assertThat(byName(file, "case 2").scenario()).isNull();
        assertThat(file.problems()).hasSize(1);
        Message detail = file.problems().getFirst().detail();
        assertThat(detail.key()).isEqualTo("validation.frame.caseStep");
        assertThat(detail.args().subList(0, 5)).containsExactly(
                "g.yaml", "case 2", Message.of("validation.part.steps"), 1, "ldap.nope");
        assertThat(file.problems().getFirst().getMessage())
                .startsWith("g.yaml, test case \"case 2\", steps step 1 (ldap.nope): unknown step type");
        assertThat(Messages.render(detail, Locale.forLanguageTag("es")))
                .startsWith("g.yaml, caso de prueba \"case 2\", pasos, paso 1 (ldap.nope):");
    }

    @Test
    @DisplayName("Should report a bad group setup once, on every case that inherits it")
    void testBadGroupSetupReportedOnce() {
        ScenarioFile file = read("""
                name: grp
                setup:
                  - ldap.create: { dn: "cn=a" }
                  - ldap.nope: { dn: "cn=a" }
                tests:
                  - name: a
                    steps:
                      - ldap.verify: { dn: "cn=a" }
                  - name: b
                    steps:
                      - ldap.verify: { dn: "cn=b" }
                  - name: own
                    setup:
                      - ldap.create: { dn: "cn=c" }
                    steps:
                      - ldap.verify: { dn: "cn=c" }
                """);

        assertThat(file.problems()).hasSize(1);
        ValidationException problem = file.problems().getFirst();
        assertThat(problem.detail().key()).isEqualTo("validation.frame.groupStep");
        assertThat(problem.detail().args().subList(0, 4))
                .containsExactly("g.yaml", Message.of("validation.part.setup"), 2, "ldap.nope");
        assertThat(problem.getMessage()).startsWith("g.yaml, group setup step 2 (ldap.nope): ");
        assertThat(byName(file, "a").problem()).isSameAs(problem);
        assertThat(byName(file, "b").problem()).isSameAs(problem);
        assertThat(byName(file, "own").valid()).isTrue();
    }

    @Test
    @DisplayName("Should turn a group structure error into one file problem with no cases")
    void testStructureErrorIsOneFileProblem() {
        ScenarioFile file = read("""
                name: grp
                tests:
                  - name: a
                    steps:
                      - ldap.verify: { dn: "cn=a" }
                  - name: a
                    steps:
                      - ldap.verify: { dn: "cn=b" }
                """);

        assertThat(file.cases()).isEmpty();
        assertThat(file.problems()).hasSize(1);
        assertThat(file.problems().getFirst().detail().args().get(1))
                .isEqualTo(Message.of("validation.load.testNameDuplicate", "a"));
    }

    @Test
    @DisplayName("Should turn a YAML syntax error into one file problem with no cases")
    void testSyntaxErrorIsOneFileProblem() {
        ScenarioFile file = read("name: [unclosed\n");

        assertThat(file.cases()).isEmpty();
        assertThat(file.problems()).hasSize(1);
    }

    @Test
    @DisplayName("Should number a case step from the start of the case's steps, not of the expansion")
    void testSetupStepIndexMapping() {
        ScenarioFile file = read("""
                name: grp
                setup:
                  - ldap.create: { dn: "cn=a" }
                  - ldap.create: { dn: "cn=b" }
                tests:
                  - name: mapped
                    steps:
                      - ldap.verify: { dn: "cn=a" }
                      - ldap.verify: { dn: "cn=b", bogus: 1 }
                """);

        Message detail = byName(file, "mapped").problem().detail();
        assertThat(detail.key()).isEqualTo("validation.frame.caseStep");
        assertThat(detail.args().subList(0, 5)).containsExactly(
                "g.yaml", "mapped", Message.of("validation.part.steps"), 2, "ldap.verify");
    }

    @Test
    @DisplayName("Should name a problem in a case's own setup or cleanup by that part")
    void testCaseSetupAndCleanupParts() {
        ScenarioFile file = read("""
                name: grp
                tests:
                  - name: bad setup
                    setup:
                      - ldap.create: { }
                    steps:
                      - ldap.verify: { dn: "cn=a" }
                  - name: bad cleanup
                    steps:
                      - ldap.verify: { dn: "cn=a" }
                    cleanup:
                      - ldap.delete: { dn: "${nobody}" }
                """);

        Message setup = byName(file, "bad setup").problem().detail();
        assertThat(setup.args().subList(0, 5)).containsExactly(
                "g.yaml", "bad setup", Message.of("validation.part.setup"), 1, "ldap.create");
        Message cleanup = byName(file, "bad cleanup").problem().detail();
        assertThat(cleanup.args().subList(0, 5)).containsExactly(
                "g.yaml", "bad cleanup", Message.of("validation.part.cleanup"), 1, "ldap.delete");
        assertThat(file.problems()).hasSize(2);
    }

    @Test
    @DisplayName("Should report a case without its own steps as that case's problem, even with a group setup")
    void testCaseWithoutStepsIsInvalid() {
        ScenarioFile file = read("""
                name: grp
                setup:
                  - ldap.create: { dn: "cn=a" }
                tests:
                  - name: empty
                    steps: []
                  - name: fine
                    steps:
                      - ldap.verify: { dn: "cn=a" }
                """);

        Message detail = byName(file, "empty").problem().detail();
        assertThat(detail.key()).isEqualTo("validation.frame.case");
        assertThat(detail.args()).containsExactly("g.yaml", "empty", Message.of("validation.noSteps"));
        assertThat(byName(file, "fine").valid()).isTrue();
        assertThat(file.problems()).hasSize(1);
    }

    @Test
    @DisplayName("Should report a case fixture problem framed by the test case")
    void testCaseFixtureProblem() {
        ScenarioFile file = read("""
                name: grp
                tests:
                  - name: odd
                    fixtures:
                      user: { generate: no-such-generator }
                    steps:
                      - ldap.verify: { dn: "cn=a" }
                """);

        Message detail = byName(file, "odd").problem().detail();
        assertThat(detail.key()).isEqualTo("validation.frame.case");
        assertThat(((Message) detail.args().get(2)).key()).isEqualTo("validation.fixture.unknownGenerator");
    }
}
