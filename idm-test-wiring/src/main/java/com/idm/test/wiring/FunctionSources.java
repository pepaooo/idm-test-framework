package com.idm.test.wiring;

import com.idm.test.engine.functions.FunctionSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Reads the function library's files: every {@code .js} file under a {@code functions/} folder, recursively, in
 * name order. A name is the path under the folder with {@code /} separators. Anything under a dot-name and the
 * top-level {@code lib/} folder (which holds JARs, not functions) is skipped. The files are read as bytes;
 * decoding is the library's job.
 */
public final class FunctionSources {

    private static final String LIB = "lib";

    private FunctionSources() {
    }

    /** The library files of {@code functionsDir}; none when it is not a directory. */
    public static List<FunctionSource> fromDirectory(Path functionsDir) {
        if (!Files.isDirectory(functionsDir)) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        try (Stream<Path> files = Files.walk(functionsDir)) {
            files.filter(Files::isRegularFile).forEach(file -> {
                String name = functionsDir.relativize(file).toString().replace('\\', '/');
                if (name.endsWith(".js") && !skipped(name)) {
                    names.add(name);
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException("Could not list functions in " + functionsDir, e);
        }
        names.sort(null);
        List<FunctionSource> sources = new ArrayList<>();
        for (String name : names) {
            try {
                sources.add(new FunctionSource(name, Files.readAllBytes(functionsDir.resolve(name))));
            } catch (IOException e) {
                throw new UncheckedIOException("Could not read function file " + name, e);
            }
        }
        return List.copyOf(sources);
    }

    /** The library files under the classpath directory {@code root}; none when it is not on the classpath. */
    public static List<FunctionSource> fromClasspath(String root) {
        var url = FunctionSources.class.getClassLoader().getResource(root);
        if (url == null) {
            return List.of();
        }
        try {
            return fromDirectory(Path.of(url.toURI()));
        } catch (URISyntaxException e) {
            throw new UncheckedIOException(new IOException("Could not resolve " + url, e));
        }
    }

    private static boolean skipped(String name) {
        if (name.startsWith(LIB + "/")) {
            return true;
        }
        for (String segment : name.split("/")) {
            if (segment.startsWith(".")) {
                return true;
            }
        }
        return false;
    }
}
