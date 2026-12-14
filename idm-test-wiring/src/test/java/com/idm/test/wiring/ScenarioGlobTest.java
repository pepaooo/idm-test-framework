package com.idm.test.wiring;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@code -Dscenario} narrows a run to the files an author is working on. A filter that
 * selects nothing must fail, never pass having run zero scenarios, so most of these tests
 * are about the refusals.
 * <p>
 * Tests {@link ScenarioGlob#select} directly with the pattern as an argument, so nothing
 * here sets a system property that could leak into other tests.
 */
@DisplayName("Scenario filter (-Dscenario)")
class ScenarioGlobTest {

    // Includes the deprovisioning-* and *-provisioning names that a substring match on
    // "provisioning" would wrongly select, so the group test below proves the glob does not.
    private static final List<String> FILES = List.of(
            "database-provisioning.yaml",
            "deprovisioning-user-delete.yaml",
            "deprovisioning-user-disable.yaml",
            "provisioning-minimal-user.yaml",
            "provisioning-user-to-ldap.yaml",
            "roles-assign-multiple.yaml",
            "user-provisioning.yaml");

    @Test
    @DisplayName("No filter returns every file unchanged")
    void testNoFilterReturnsEverything() {
        assertThat(ScenarioGlob.select(FILES, null)).containsExactlyElementsOf(FILES);
    }

    @Test
    @DisplayName("An exact file name selects that one file")
    void testExactNameSelectsOneFile() {
        assertThat(ScenarioGlob.select(FILES, "provisioning-user-to-ldap.yaml"))
                .containsExactly("provisioning-user-to-ldap.yaml");
    }

    @Test
    @DisplayName("A file name without .yaml selects the same file")
    void testNameWithoutExtensionSelectsFile() {
        assertThat(ScenarioGlob.select(FILES, "provisioning-user-to-ldap"))
                .containsExactly("provisioning-user-to-ldap.yaml");
    }

    @Test
    @DisplayName("A group glob selects its group and nothing that merely contains the word")
    void testGroupGlobIsPrecise() {
        assertThat(ScenarioGlob.select(FILES, "provisioning-*"))
                .containsExactly("provisioning-minimal-user.yaml", "provisioning-user-to-ldap.yaml");
    }

    @Test
    @DisplayName("A brace glob selects two groups")
    void testBraceGlobSelectsTwoGroups() {
        assertThat(ScenarioGlob.select(FILES, "{provisioning-*,roles-*}"))
                .containsExactly(
                        "provisioning-minimal-user.yaml",
                        "provisioning-user-to-ldap.yaml",
                        "roles-assign-multiple.yaml");
    }

    @Test
    @DisplayName("An invalid glob fails, naming the pattern")
    void testInvalidGlobFails() {
        assertThatThrownBy(() -> ScenarioGlob.select(FILES, "provisioning-["))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("-Dscenario=provisioning-[")
                .hasMessageContaining("not a valid glob");
    }

    @Test
    @DisplayName("A pattern that matches nothing returns an empty list, leaving the message to the caller")
    void testNoMatchIsEmpty() {
        assertThat(ScenarioGlob.select(FILES, "provisoning-user-to-ldap.yaml")).isEmpty();
    }

    @Test
    @DisplayName("A .yml file is selected by its name without the extension")
    void testYmlExtensionIsStripped() {
        assertThat(ScenarioGlob.select(List.of("a.yml", "b.yaml"), "a")).containsExactly("a.yml");
    }

    @Test
    @DisplayName("A pattern splits at the first # into file glob and case glob")
    void testPatternSplit() {
        assertThat(ScenarioPattern.parse("app*.yaml#mod*")).isEqualTo(new ScenarioPattern("app*.yaml", "mod*"));
        assertThat(ScenarioPattern.parse("app.yaml")).isEqualTo(new ScenarioPattern("app.yaml", null));
        assertThat(ScenarioPattern.parse("a#b#c")).isEqualTo(new ScenarioPattern("a", "b#c"));
        assertThatThrownBy(() -> ScenarioPattern.parse("app.yaml#"))
                .isInstanceOf(ScenarioGlob.InvalidPatternException.class);
    }

    @Test
    @DisplayName("An escaped case name matches exactly that name")
    void testEscapedCaseMatchesExactly() {
        assertThat(ScenarioGlob.matchesCase(ScenarioGlob.escape("create [admin]"), "create [admin]")).isTrue();
        assertThat(ScenarioGlob.matchesCase(ScenarioGlob.escape("create [admin]"), "create a")).isFalse();
        assertThat(ScenarioGlob.matchesCase(ScenarioGlob.escape("a*b"), "a*b")).isTrue();
        assertThat(ScenarioGlob.matchesCase(ScenarioGlob.escape("a*b"), "axxb")).isFalse();
        assertThat(ScenarioGlob.matchesCase(ScenarioGlob.escape("a#b{1}"), "a#b{1}")).isTrue();
        assertThat(ScenarioGlob.matchesCase("mod*", "modify")).isTrue();
        assertThat(ScenarioGlob.matchesCase("mod*", "Modify")).isFalse();
    }

    @Test
    @DisplayName("A bad case glob is refused")
    void testBadCaseGlob() {
        assertThatThrownBy(() -> ScenarioGlob.matchesCase("[", "x"))
                .isInstanceOf(ScenarioGlob.InvalidPatternException.class);
    }

    @Test
    @DisplayName("A case name is plain text: * and ? match /, odd characters match, case matters")
    void testCaseNamesArePlainText() {
        assertThat(ScenarioGlob.matchesCase("create*", "create/delete user")).isTrue();
        assertThat(ScenarioGlob.matchesCase("a?b", "a/b")).isTrue();
        assertThat(ScenarioGlob.matchesCase(ScenarioGlob.escape("a//b"), "a//b")).isTrue();
        assertThat(ScenarioGlob.matchesCase(ScenarioGlob.escape("trailing/"), "trailing/")).isTrue();
        assertThat(ScenarioGlob.matchesCase("Create user: *", "Create user: admin")).isTrue();
        assertThat(ScenarioGlob.matchesCase(ScenarioGlob.escape("say \"hi\" <x>|y"), "say \"hi\" <x>|y")).isTrue();
        assertThat(ScenarioGlob.matchesCase("create*", "Create user")).isFalse();
        assertThat(ScenarioGlob.matchesCase("[a-c]x", "bx")).isTrue();
        assertThat(ScenarioGlob.matchesCase("[!a-c]x", "bx")).isFalse();
        assertThat(ScenarioGlob.matchesCase("{foo,bar}*", "bar baz")).isTrue();
        assertThat(ScenarioGlob.matchesCase("{foo,bar}*", "baz")).isFalse();
    }

    @Test
    @DisplayName("An escaped # stays in the file glob, so escape() and parse() agree")
    void testEscapedHashStaysInFileGlob() {
        assertThat(ScenarioPattern.parse(ScenarioGlob.escape("a#b.yaml")))
                .isEqualTo(new ScenarioPattern("a\\#b.yaml", null));
        assertThat(ScenarioGlob.select(List.of("a#b.yaml", "ab.yaml"), ScenarioPattern.parse(
                ScenarioGlob.escape("a#b.yaml")).file())).containsExactly("a#b.yaml");
        assertThat(ScenarioPattern.parse("a\\#b.yaml#case")).isEqualTo(new ScenarioPattern("a\\#b.yaml", "case"));
    }
}
