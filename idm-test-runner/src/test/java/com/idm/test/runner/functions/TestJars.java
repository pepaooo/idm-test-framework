package com.idm.test.runner.functions;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

/** Builds a real JAR from compiled test classes, as a workspace's {@code functions/lib/} would hold. */
public final class TestJars {

    private TestJars() {
    }

    /** Writes {@code classes} (their {@code .class} files as compiled) into {@code folder/name}. */
    public static Path jarOf(Path folder, String name, Class<?>... classes) {
        Path jar = folder.resolve(name);
        try {
            Files.createDirectories(folder);
            try (OutputStream file = Files.newOutputStream(jar); JarOutputStream out = new JarOutputStream(file)) {
                for (Class<?> type : classes) {
                    String entry = type.getName().replace('.', '/') + ".class";
                    try (InputStream bytes = type.getClassLoader().getResourceAsStream(entry)) {
                        if (bytes == null) {
                            throw new IllegalStateException("no class file for " + type.getName());
                        }
                        out.putNextEntry(new JarEntry(entry));
                        bytes.transferTo(out);
                        out.closeEntry();
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return jar;
    }
}
