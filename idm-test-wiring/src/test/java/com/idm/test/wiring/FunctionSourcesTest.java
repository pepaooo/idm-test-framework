package com.idm.test.wiring;

import com.idm.test.engine.functions.FunctionSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Function sources")
class FunctionSourcesTest {

    private static void write(Path file, String text) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("A directory yields its .js files in name order, sub-folders included, with / separators")
    void testOrderAndSubFolders(@TempDir Path dir) throws Exception {
        write(dir.resolve("b.js"), "function b() { return 2; }");
        write(dir.resolve("a.js"), "function a() { return 1; }");
        write(dir.resolve("hr/ids.js"), "function ids() { return 3; }");
        write(dir.resolve("notes.txt"), "not a function file");

        List<FunctionSource> sources = FunctionSources.fromDirectory(dir);

        assertThat(sources).extracting(FunctionSource::name).containsExactly("a.js", "b.js", "hr/ids.js");
        assertThat(new String(sources.get(0).bytes(), StandardCharsets.UTF_8)).isEqualTo("function a() { return 1; }");
    }

    @Test
    @DisplayName("Dot-files and files in dot-folders are skipped; a .js file in lib/ is a library file, a JAR is not")
    void testSkips(@TempDir Path dir) throws Exception {
        write(dir.resolve("a.js"), "function a() {}");
        write(dir.resolve(".hidden.js"), "function hidden() {}");
        write(dir.resolve(".git/x.js"), "function x() {}");
        write(dir.resolve("lib/helper.js"), "function helper() {}");
        write(dir.resolve("hr/lib/inner.js"), "function inner() {}");
        write(dir.resolve("lib/acme.jar"), "PK");

        assertThat(FunctionSources.fromDirectory(dir)).extracting(FunctionSource::name)
                .containsExactly("a.js", "hr/lib/inner.js", "lib/helper.js");
    }

    @Test
    @DisplayName("A missing directory yields no sources")
    void testMissingDirectory(@TempDir Path dir) {
        assertThat(FunctionSources.fromDirectory(dir.resolve("nope"))).isEmpty();
    }

    @Test
    @DisplayName("A classpath root yields its .js files; one that is not there yields none")
    void testClasspath() {
        assertThat(FunctionSources.fromClasspath("function-sources-fixture")).extracting(FunctionSource::name)
                .containsExactly("one.js", "sub/two.js");
        assertThat(FunctionSources.fromClasspath("no-such-functions")).isEmpty();
    }
}
