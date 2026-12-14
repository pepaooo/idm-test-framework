package com.idm.test.wiring;

import com.idm.test.engine.ScenarioValidator;
import com.idm.test.engine.model.ScenarioFile;
import com.idm.test.engine.model.TestCase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Scenario selection (file#case)")
class ScenarioSelectionTest {

    private final ScenarioValidator validator = EngineFactory.validator(StepRegistry.forValidation());

    private static void write(Path root, String name, String yaml) throws IOException {
        Files.writeString(root.resolve(name), yaml);
    }

    private static Path folder(Path root) throws IOException {
        write(root, "group.yaml", """
                name: grp
                tests:
                  - name: create user
                    steps:
                      - ldap.verify: { dn: "cn=a,ou=users", expect: { sn: A } }
                  - name: create admin
                    steps:
                      - ldap.verify: { dn: "cn=b,ou=users", expect: { sn: B } }
                  - name: modify user
                    steps:
                      - ldap.verify: { dn: "cn=c,ou=users", expect: { sn: C } }
                """);
        write(root, "single.yaml", """
                name: single
                steps:
                  - ldap.verify: { dn: "cn=s,ou=users", expect: { sn: S } }
                """);
        return root;
    }

    private ScenarioSelection.Selection load(Path root, String... patterns) throws IOException {
        return ScenarioSelection.load(new DirectoryScenarioSource(root), List.of(patterns), validator);
    }

    @Test
    @DisplayName("No pattern takes every file and every case")
    void testNoPattern(@TempDir Path root) throws IOException {
        var selection = load(folder(root));

        assertThat(selection.cases()).extracting(TestCase::key)
                .containsExactly("group.yaml#create user", "group.yaml#create admin", "group.yaml#modify user",
                        "single.yaml");
        assertThat(selection.runnable()).hasSize(4);
        assertThat(selection.unmatched()).isEmpty();
    }

    @Test
    @DisplayName("A case glob keeps only the matching cases of the file")
    void testCaseGlob(@TempDir Path root) throws IOException {
        var selection = load(folder(root), "group.yaml#create*");

        assertThat(selection.files()).hasSize(1);
        assertThat(selection.cases()).extracting(TestCase::key)
                .containsExactly("group.yaml#create user", "group.yaml#create admin");
        assertThat(selection.unmatched()).isEmpty();
    }

    @Test
    @DisplayName("A case glob matching no case is unmatched")
    void testUnmatchedCase(@TempDir Path root) throws IOException {
        var selection = load(folder(root), "group.yaml#zzz");

        assertThat(selection.unmatched()).containsExactly("group.yaml#zzz");
        assertThat(selection.cases()).isEmpty();
    }

    @Test
    @DisplayName("A file pattern matching no file is unmatched")
    void testUnmatchedFile(@TempDir Path root) throws IOException {
        var selection = load(folder(root), "nope.yaml", "single.yaml");

        assertThat(selection.unmatched()).containsExactly("nope.yaml");
        assertThat(selection.cases()).extracting(TestCase::key).containsExactly("single.yaml");
    }

    @Test
    @DisplayName("A case selected by two patterns appears once")
    void testNoDuplicates(@TempDir Path root) throws IOException {
        var selection = load(folder(root), "group.yaml#create*", "group*#*admin");

        assertThat(selection.cases()).extracting(TestCase::key)
                .containsExactly("group.yaml#create user", "group.yaml#create admin");
    }

    @Test
    @DisplayName("A broken group file selected with a case pattern stays, with its one problem")
    void testBrokenFile(@TempDir Path root) throws IOException {
        write(root, "broken.yaml", "name: grp\ntests: [ not, a, case ]\n");
        var selection = load(root, "broken.yaml#x");

        assertThat(selection.files()).hasSize(1);
        assertThat(selection.files().getFirst().problems()).hasSize(1);
        assertThat(selection.unmatched()).isEmpty();
    }

    @Test
    @DisplayName("A file that cannot be read is a broken file with that one problem, not a failed selection")
    void testUnreadableFile() {
        ScenarioSource source = new ScenarioSource() {
            @Override
            public List<String> names() {
                return List.of("locked.yaml");
            }

            @Override
            public java.io.InputStream open(String name) throws IOException {
                throw new java.nio.file.AccessDeniedException(name);
            }

            @Override
            public String describe() {
                return "test source";
            }
        };

        var selection = ScenarioSelection.load(source, List.of(), validator);

        assertThat(selection.files()).singleElement().satisfies(file -> {
            assertThat(file.cases()).isEmpty();
            assertThat(file.problems()).singleElement().asString().contains("locked.yaml", "AccessDeniedException");
        });
    }

    @Test
    @DisplayName("A bad case glob throws even when no file or case could match")
    void testBadCaseGlobAlwaysThrows(@TempDir Path root) throws IOException {
        folder(root);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> load(root, "missing.yaml#["))
                .isInstanceOf(ScenarioGlob.InvalidPatternException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> load(root, "single.yaml#["))
                .isInstanceOf(ScenarioGlob.InvalidPatternException.class);
    }

    @Test
    @DisplayName("A single-test file selected with a case part is unmatched")
    void testSingleFileWithCasePart(@TempDir Path root) throws IOException {
        var selection = load(folder(root), "single.yaml#anything");

        assertThat(selection.cases()).isEmpty();
        assertThat(selection.unmatched()).containsExactly("single.yaml#anything");
    }

    @Test
    @DisplayName("An escaped case name with spaces and brackets selects exactly that case")
    void testEscapedCaseNameEndToEnd(@TempDir Path root) throws IOException {
        write(root, "odd.yaml", """
                name: grp
                tests:
                  - name: "create [admin]: a/b"
                    steps:
                      - ldap.verify: { dn: "cn=a,ou=users", expect: { sn: A } }
                  - name: "create a"
                    steps:
                      - ldap.verify: { dn: "cn=b,ou=users", expect: { sn: B } }
                """);
        var selection = load(root, "odd.yaml#" + ScenarioGlob.escape("create [admin]: a/b"));

        assertThat(selection.cases()).extracting(TestCase::key).containsExactly("odd.yaml#create [admin]: a/b");
        assertThat(selection.unmatched()).isEmpty();
    }

    @Test
    @DisplayName("A file with # in its name is selected by its escaped name, and is a problem of the whole file")
    void testEscapedFileName(@TempDir Path root) throws IOException {
        write(root, "a#b.yaml", "name: s\nsteps:\n  - ldap.verify: { dn: \"cn=s\", expect: { sn: S } }\n");
        var selection = load(root, ScenarioGlob.escape("a#b.yaml"));

        assertThat(selection.files()).singleElement().satisfies(file -> {
            assertThat(file.sourceName()).isEqualTo("a#b.yaml");
            assertThat(file.cases()).isEmpty();
            assertThat(file.problems()).singleElement()
                    .satisfies(problem -> assertThat(problem.getMessage()).contains("may not contain \"#\""));
        });
    }

    @Test
    @DisplayName("Should take files in the order of the first pattern that names each")
    void testPatternOrder(@TempDir Path root) throws IOException {
        for (String name : List.of("a.yaml", "b1.yaml", "b2.yaml")) {
            write(root, name, "name: s\nsteps:\n  - ldap.verify: { dn: \"cn=s\", expect: { sn: S } }\n");
        }

        assertThat(load(root, "b*", "a*", "b1*").files()).extracting(ScenarioFile::sourceName)
                .containsExactly("b1.yaml", "b2.yaml", "a.yaml");
        assertThat(load(root, "a*").files()).extracting(ScenarioFile::sourceName).containsExactly("a.yaml");
    }
}
