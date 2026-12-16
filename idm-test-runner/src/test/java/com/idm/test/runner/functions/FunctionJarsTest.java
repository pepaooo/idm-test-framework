package com.idm.test.runner.functions;

import com.idm.test.engine.i18n.Messages;
import com.idm.test.runner.UsageException;
import com.idm.test.runner.Workspace;
import com.idm.test.runner.functions.testjar.EmployeeIds;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Function JARs")
class FunctionJarsTest {

    @TempDir
    Path temp;

    @Test
    @DisplayName("Should have no class loader for a missing or empty lib folder")
    void testMissingOrEmpty() throws Exception {
        try (FunctionJars jars = FunctionJars.open(temp.resolve("functions/lib"))) {
            assertThat(jars.loader()).isNull();
        }
        Path empty = Files.createDirectories(temp.resolve("empty/lib"));
        Files.writeString(empty.resolve("notes.txt"), "not a jar");
        try (FunctionJars jars = FunctionJars.open(empty)) {
            assertThat(jars.loader()).isNull();
        }
    }

    @Test
    @DisplayName("Should refuse a file that is not a JAR, naming it")
    void testNotAZip() throws Exception {
        Path lib = Files.createDirectories(temp.resolve("functions/lib"));
        Files.writeString(lib.resolve("broken.jar"), "this is not a zip file");

        assertThatThrownBy(() -> FunctionJars.open(lib))
                .isInstanceOfSatisfying(UsageException.class, e ->
                        assertThat(Messages.render(e.detail(), Locale.ENGLISH)).contains("functions/lib/broken.jar"));
    }

    @Test
    @DisplayName("Should load a JAR's classes from a path with spaces and Ñ, the platform loader as parent")
    void testLoadsFromUnusualPath() throws Exception {
        Path lib = temp.resolve("My Fünctions Ñ/functions/lib");
        TestJars.jarOf(lib, "employee ids.jar", EmployeeIds.class);

        FunctionJars jars = FunctionJars.open(lib);
        try {
            ClassLoader loader = jars.loader();
            assertThat(loader).isNotNull();
            assertThat(loader.getParent()).isSameAs(ClassLoader.getPlatformClassLoader());
            Class<?> type = loader.loadClass(EmployeeIds.class.getName());
            assertThat(type.getClassLoader()).isSameAs(loader);
            assertThat(type.getMethod("next", String.class).invoke(null, "E")).isEqualTo("E-0042");
            // the framework's classes are not visible to JAR code
            assertThatThrownBy(() -> loader.loadClass(Workspace.class.getName()))
                    .isInstanceOf(ClassNotFoundException.class);
        } finally {
            jars.close();
        }
    }
}
