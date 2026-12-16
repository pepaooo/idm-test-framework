package com.idm.test.engine.functions.testjar;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * A class the tests pack into a JAR ({@code TestJars}): each call appends a line to a file, so a test can count
 * how often a trusted function really ran.
 */
public final class Counter {

    private Counter() {
    }

    /** Appends a line to {@code file} and returns {@code E<lines>}, the number of calls so far. */
    public static String next(String file) throws IOException {
        Path path = Path.of(file);
        Files.writeString(path, "called\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
        return "E" + Files.readAllLines(path).size();
    }
}
