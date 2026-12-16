package com.idm.test.runner.functions;

import com.idm.test.engine.functions.FunctionEnvironment;
import com.idm.test.engine.functions.JavaClassList;
import com.idm.test.engine.i18n.Messages;
import com.idm.test.runner.UsageException;
import com.idm.test.runner.Workspace;
import com.idm.test.runner.functions.testjar.EmployeeIds;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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
    @DisplayName("Should refuse a JAR whose manifest names a Class-Path, which the hash would not cover, naming it")
    void testManifestClassPathRefused() throws Exception {
        Path lib = Files.createDirectories(temp.resolve("functions/lib"));
        java.util.jar.Manifest manifest = new java.util.jar.Manifest();
        manifest.getMainAttributes().put(java.util.jar.Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(java.util.jar.Attributes.Name.CLASS_PATH, "file:///opt/elsewhere/other.jar");
        try (java.util.jar.JarOutputStream out = new java.util.jar.JarOutputStream(
                Files.newOutputStream(lib.resolve("pulls-more.jar")), manifest)) {
            out.putNextEntry(new java.util.jar.JarEntry("empty.txt"));
            out.closeEntry();
        }

        assertThatThrownBy(() -> FunctionJars.open(lib))
                .isInstanceOfSatisfying(UsageException.class, e ->
                        assertThat(Messages.render(e.detail(), Locale.ENGLISH))
                                .contains("functions/lib/pulls-more.jar", "Class-Path"));
        try (java.util.stream.Stream<Path> left = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            assertThat(left.filter(p -> p.getFileName().toString().startsWith("idmtest-function-jars"))
                    .filter(p -> Files.exists(p.resolve("pulls-more.jar")))).isEmpty();
        }
    }

    @Test
    @DisplayName("Should run the JAR bytes it hashed, though the workspace JAR changes after, and delete the snapshot")
    void testLoadsTheHashedSnapshot() throws Exception {
        Path functions = Files.createDirectories(temp.resolve("functions"));
        Path jar = TestJars.jarOf(functions.resolve("lib"), "employee-ids.jar", EmployeeIds.class);
        FunctionSettings settings = new FunctionSettings(JavaClassList.DEFAULT_PATTERNS,
                FunctionEnvironment.DEFAULT_TIMEOUT, Map.of(), Map.of());
        String approved = LibraryHash.of(functions, settings);

        FunctionJars jars = FunctionJars.open(functions.resolve("lib"));
        Path snapshot = jars.snapshot();
        try {
            assertThat(LibraryHash.of(List.of(), jars.jars(), settings)).isEqualTo(approved);
            // the same class, its body changed: it would return E-9999
            Files.write(jar, otherBody(Files.readAllBytes(jar)));
            assertThat(LibraryHash.of(functions, settings)).isNotEqualTo(approved);

            Class<?> type = jars.loader().loadClass(EmployeeIds.class.getName());
            assertThat(type.getMethod("next", String.class).invoke(null, "E")).isEqualTo("E-0042");
            assertThat(snapshot).isDirectory().isNotEqualTo(jar.getParent());
        } finally {
            jars.close();
        }
        assertThat(snapshot).doesNotExist();
    }

    /** {@code jar} with {@code EmployeeIds}' constant {@code -0042} turned into {@code -9999}. */
    private static byte[] otherBody(byte[] jar) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (java.util.jar.JarInputStream in = new java.util.jar.JarInputStream(new java.io.ByteArrayInputStream(jar));
             java.util.jar.JarOutputStream copy = new java.util.jar.JarOutputStream(out)) {
            for (java.util.jar.JarEntry entry = in.getNextJarEntry(); entry != null; entry = in.getNextJarEntry()) {
                byte[] bytes = in.readAllBytes();
                String text = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1);
                assertThat(text).contains("-0042");
                copy.putNextEntry(new java.util.jar.JarEntry(entry.getName()));
                copy.write(text.replace("-0042", "-9999").getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
                copy.closeEntry();
            }
        }
        return out.toByteArray();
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
