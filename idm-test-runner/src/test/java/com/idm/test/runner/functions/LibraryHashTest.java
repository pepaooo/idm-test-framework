package com.idm.test.runner.functions;

import com.idm.test.engine.functions.FunctionEnvironment;
import com.idm.test.engine.functions.JavaClassList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Library hash")
class LibraryHashTest {

    @TempDir
    Path temp;

    private Path functions;

    @BeforeEach
    void setUp() throws Exception {
        functions = Files.createDirectories(temp.resolve("functions"));
        Files.writeString(functions.resolve("naming.js"), "function loginName(a, b) { return a + b; }\n");
        Files.createDirectories(functions.resolve("hr"));
        Files.writeString(functions.resolve("hr/ids.js"), "function nextId(p) { return p; }\n");
        Files.createDirectories(functions.resolve("lib"));
        Files.write(functions.resolve("lib/idgen.jar"), new byte[]{1, 2, 3});
    }

    private static FunctionSettings settings(List<String> classes, Map<String, String> written) {
        return new FunctionSettings(classes, FunctionEnvironment.DEFAULT_TIMEOUT, written, written);
    }

    private static FunctionSettings settings() {
        Map<String, String> written = new LinkedHashMap<>();
        written.put("idgenUrl", "https://idgen.example.test");
        written.put("idgenPassword", "${A}");
        return settings(JavaClassList.DEFAULT_PATTERNS, written);
    }

    /** Settings bound from an environment as a run binds them, {@code A} resolving to {@code valueOfA}. */
    private static FunctionSettings bound(String passwordAsWritten, String valueOfA) {
        StandardEnvironment environment = new StandardEnvironment();
        Map<String, Object> file = new LinkedHashMap<>();
        file.put("idm.test.functions.settings.idgenUrl", "https://idgen.example.test");
        file.put("idm.test.functions.settings.idgenPassword", passwordAsWritten);
        environment.getPropertySources().addFirst(new MapPropertySource("settings", file));
        environment.getPropertySources().addLast(new MapPropertySource("secrets", Map.of("A", valueOfA, "B", "b-value")));
        return FunctionSettings.from(environment);
    }

    @Test
    @DisplayName("Should cover a .js file in lib/, which is a library file")
    void testCoversJsInLib() throws Exception {
        String before = LibraryHash.of(functions, settings());
        Files.writeString(functions.resolve("lib/helper.js"), "function helper() { return 1; }\n");

        assertThat(LibraryHash.of(functions, settings())).isNotEqualTo(before);
    }

    @Test
    @DisplayName("Should be a stable SHA-256 hex of the same library")
    void testStable() {
        String hash = LibraryHash.of(functions, settings());

        assertThat(hash).matches("[0-9a-f]{64}");
        assertThat(LibraryHash.of(functions, settings())).isEqualTo(hash);
    }

    @Test
    @DisplayName("Should change with a .js byte, a .js rename and a JAR byte")
    void testChangesWithFiles() throws Exception {
        String before = LibraryHash.of(functions, settings());

        Files.writeString(functions.resolve("hr/ids.js"), "function nextId(p) { return p + 1; }\n");
        String changedJs = LibraryHash.of(functions, settings());
        assertThat(changedJs).isNotEqualTo(before);

        Files.move(functions.resolve("hr/ids.js"), functions.resolve("hr/ids2.js"));
        String renamed = LibraryHash.of(functions, settings());
        assertThat(renamed).isNotEqualTo(changedJs);

        Files.write(functions.resolve("lib/idgen.jar"), new byte[]{1, 2, 4});
        assertThat(LibraryHash.of(functions, settings())).isNotEqualTo(renamed);
    }

    @Test
    @DisplayName("Should change with an allow-list entry, a literal setting, and ${A} changed to ${B}")
    void testChangesWithSettings() {
        String before = LibraryHash.of(functions, settings());

        List<String> classes = new ArrayList<>(JavaClassList.DEFAULT_PATTERNS);
        classes.add("java.io.File");
        assertThat(LibraryHash.of(functions, settings(classes, settings().settingsAsWritten()))).isNotEqualTo(before);

        Map<String, String> literal = new LinkedHashMap<>(settings().settingsAsWritten());
        literal.put("idgenUrl", "https://elsewhere.example.test");
        assertThat(LibraryHash.of(functions, settings(JavaClassList.DEFAULT_PATTERNS, literal))).isNotEqualTo(before);

        assertThat(LibraryHash.of(functions, bound("${B}", "a-value")))
                .isNotEqualTo(LibraryHash.of(functions, bound("${A}", "a-value")));
    }

    @Test
    @DisplayName("Should not change when only the value behind ${A} changes")
    void testSecretValueDoesNotCount() {
        FunctionSettings one = bound("${A}", "first-secret-value");
        FunctionSettings two = bound("${A}", "second-secret-value");

        assertThat(one.settingsAsWritten()).containsEntry("idgenPassword", "${A}");
        assertThat(one.settingsResolved()).containsEntry("idgenPassword", "first-secret-value");
        assertThat(LibraryHash.of(functions, one)).isEqualTo(LibraryHash.of(functions, two));
    }

    @Test
    @DisplayName("Should bind the defaults when the profile sets nothing")
    void testDefaults() {
        FunctionSettings settings = FunctionSettings.from(new StandardEnvironment());

        assertThat(settings.javaClasses()).isEqualTo(JavaClassList.DEFAULT_PATTERNS);
        assertThat(settings.timeout()).isEqualTo(FunctionEnvironment.DEFAULT_TIMEOUT);
        assertThat(settings.settingsAsWritten()).isEmpty();
    }
}
