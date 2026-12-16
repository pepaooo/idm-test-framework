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
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

/**
 * The workspace's own JARs for functions, {@code functions/lib/*.jar}, in one class loader per run. Its parent is
 * the platform class loader, so JAR code cannot see the framework's classes. Closing it hands it to
 * {@link AbandonedCalls#closeWhenFree}: it is never closed under a call that is still running.
 */
public final class FunctionJars implements AutoCloseable {

    private final URLClassLoader loader;
    private boolean closed;

    private FunctionJars(URLClassLoader loader) {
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

    /**
     * One class loader over the JARs of {@code libDir}; none when there are none.
     *
     * @throws UsageException naming a file that is not a JAR
     */
    public static FunctionJars open(Path libDir) {
        List<URL> urls = new ArrayList<>();
        for (Path jar : list(libDir)) {
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                zip.size();
            } catch (IOException e) {
                throw new UsageException(Message.of("runner.functions.badJar", jar.getFileName().toString(),
                        e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            }
            try {
                urls.add(jar.toUri().toURL());
            } catch (MalformedURLException e) {
                throw new UncheckedIOException(e);
            }
        }
        return new FunctionJars(urls.isEmpty() ? null
                : new URLClassLoader("idmtest-functions", urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader()));
    }

    /** The class loader over the JARs; null when there are none. */
    public ClassLoader loader() {
        return loader;
    }

    /** Closes the class loader once no abandoned call can still be using it. */
    @Override
    public synchronized void close() {
        if (loader != null && !closed) {
            closed = true;
            AbandonedCalls.closeWhenFree(loader);
        }
    }
}
