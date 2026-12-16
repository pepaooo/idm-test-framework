package com.idm.test.runner.functions;

import com.idm.test.engine.functions.AbandonedCalls;
import com.idm.test.engine.spi.Message;
import com.idm.test.runner.UsageException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

/**
 * The workspace's own JARs for functions, {@code functions/lib/*.jar}, in one class loader per run.
 * <p>
 * Each JAR is read once into a snapshot: its bytes are what the library hash covers ({@link #jars()}), and they
 * are written to a private temporary folder of the run, which the class loader reads. A JAR changed in the
 * workspace after the run started is not loaded: the code that runs is the code that was hashed and approved.
 * <p>
 * A JAR whose manifest has a {@code Class-Path} is refused: it would load code outside the snapshot.
 * The loader's parent is the platform class loader, so JAR code cannot see the framework's classes. Closing hands
 * the loader to {@link AbandonedCalls#closeWhenFree}: it is never closed under a call that is still running; once
 * closed, the snapshot folder is deleted.
 */
public final class FunctionJars implements AutoCloseable {

    /** One JAR as read: its file name in {@code functions/lib/} and its bytes. */
    public record Jar(String name, byte[] bytes) {
    }

    private final List<Jar> jars;
    private final Path snapshot;
    private final URLClassLoader loader;
    private boolean closed;

    private FunctionJars(List<Jar> jars, Path snapshot, URLClassLoader loader) {
        this.jars = jars;
        this.snapshot = snapshot;
        this.loader = loader;
    }

    /**
     * The JARs directly in {@code libDir}, sorted by name; none when it is not a folder. A name starting with
     * {@code .} is not one of them.
     */
    public static List<Path> list(Path libDir) {
        if (!Files.isDirectory(libDir)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(libDir)) {
            return files.filter(Files::isRegularFile)
                    .filter(file -> {
                        String name = file.getFileName().toString();
                        return name.endsWith(".jar") && !name.startsWith(".");
                    })
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not list the JARs in " + libDir, e);
        }
    }

    /** The JARs of {@code libDir}, each read once, in {@link #list} order. */
    public static List<Jar> read(Path libDir) {
        List<Jar> jars = new ArrayList<>();
        for (Path file : list(libDir)) {
            try {
                jars.add(new Jar(file.getFileName().toString(), Files.readAllBytes(file)));
            } catch (IOException e) {
                throw new UncheckedIOException("Could not read " + file, e);
            }
        }
        return List.copyOf(jars);
    }

    /**
     * Reads the JARs of {@code libDir} once, copies them to a private temporary folder, and opens one class loader
     * over the copies; none when there are no JARs.
     *
     * @throws UsageException naming a file that is not a JAR
     */
    public static FunctionJars open(Path libDir) {
        List<Jar> jars = read(libDir);
        if (jars.isEmpty()) {
            return new FunctionJars(jars, null, null);
        }
        Path snapshot;
        try {
            // owner-only where the file system has POSIX permissions
            snapshot = Files.createTempDirectory("idmtest-function-jars");
        } catch (IOException e) {
            throw new UncheckedIOException("Could not create a folder for the function JARs", e);
        }
        try {
            List<URL> urls = new ArrayList<>();
            for (Jar jar : jars) {
                Path copy = snapshot.resolve(jar.name());
                Files.write(copy, jar.bytes());
                refuseClassPath(jar.name(), copy);
                urls.add(url(copy));
            }
            return new FunctionJars(jars, snapshot, new URLClassLoader("idmtest-functions", urls.toArray(URL[]::new),
                    ClassLoader.getPlatformClassLoader()));
        } catch (IOException e) {
            delete(snapshot);
            throw new UncheckedIOException("Could not copy the function JARs", e);
        } catch (RuntimeException e) {
            delete(snapshot);
            throw e;
        }
    }

    /**
     * Refuses a file that is not a JAR, and a JAR whose manifest names a {@code Class-Path}: the loader would pull
     * in code the library hash does not cover.
     */
    private static void refuseClassPath(String name, Path copy) {
        Manifest manifest;
        try (JarFile file = new JarFile(copy.toFile())) {
            manifest = file.getManifest();
        } catch (IOException e) {
            throw new UsageException(Message.of("runner.functions.badJar", name,
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
        if (manifest != null && manifest.getMainAttributes().containsKey(Attributes.Name.CLASS_PATH)) {
            throw new UsageException(Message.of("runner.functions.jarClassPath", name));
        }
    }

    /** The JARs as read when opened: what the library hash covers and the loader loads. */
    public List<Jar> jars() {
        return jars;
    }

    /** The class loader over the snapshot; null when there are no JARs. */
    public ClassLoader loader() {
        return loader;
    }

    /** The private folder the loader reads; null when there are no JARs. */
    Path snapshot() {
        return snapshot;
    }

    /** Closes the class loader and deletes the snapshot, once no abandoned call can still be using them. */
    @Override
    public synchronized void close() {
        if (loader != null && !closed) {
            closed = true;
            AbandonedCalls.closeWhenFree(new AutoCloseable() {
                @Override
                public void close() throws IOException {
                    try {
                        loader.close();
                    } finally {
                        delete(snapshot);
                    }
                }

                @Override
                public String toString() {
                    return "function JARs in " + snapshot;
                }
            });
        }
    }

    private static URL url(Path file) {
        try {
            return file.toUri().toURL();
        } catch (MalformedURLException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void delete(Path folder) {
        try (Stream<Path> files = Files.walk(folder)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(file);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Could not delete " + folder, e);
        }
    }
}
