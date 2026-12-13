package com.idm.test.wiring;

import java.nio.file.FileSystems;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.List;
import java.util.regex.PatternSyntaxException;

/** The {@code --scenario} / {@code -Dscenario} selection rule shared by every runner. */
public final class ScenarioGlob {

    /** System property naming the scenario file, or glob of files, to run. */
    public static final String SCENARIO_PROPERTY = "scenario";

    private ScenarioGlob() {
    }

    /**
     * Narrows {@code names} to those matching {@code pattern}, a glob tried against each name with
     * and without its {@code .yaml}/{@code .yml} extension. A null or blank pattern returns all
     * names; nothing matching returns an empty list (callers decide the message).
     *
     * @throws IllegalStateException when the pattern is not a valid glob
     */
    public static List<String> select(List<String> names, String pattern) {
        if (pattern == null || pattern.isBlank()) {
            return names;
        }
        PathMatcher matcher;
        try {
            matcher = FileSystems.getDefault().getPathMatcher("glob:" + pattern);
        } catch (PatternSyntaxException e) {
            throw new InvalidPatternException(pattern, e.getDescription(), e);
        }
        return names.stream()
                .filter(name -> matcher.matches(Path.of(name)) || matcher.matches(Path.of(stripExtension(name))))
                .toList();
    }

    /**
     * Whether {@code caseGlob} matches {@code caseName} exactly as written: glob syntax, case-sensitive.
     *
     * @throws InvalidPatternException when the glob is not valid
     */
    public static boolean matchesCase(String caseGlob, String caseName) {
        try {
            PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + caseGlob);
            try {
                return matcher.matches(Path.of(caseName));
            } catch (InvalidPathException e) {
                return false;
            }
        } catch (PatternSyntaxException e) {
            throw new InvalidPatternException(caseGlob, e.getDescription(), e);
        }
    }

    /** {@code text} as a glob that matches only {@code text}. */
    public static String escape(String text) {
        StringBuilder out = new StringBuilder();
        for (char c : text.toCharArray()) {
            if ("*?[]{}\\#".indexOf(c) >= 0) {
                out.append('\\');
            }
            out.append(c);
        }
        return out.toString();
    }

    /** The pattern is not a valid glob; the text names {@code -Dscenario}, the JUnit runners' option. */
    public static final class InvalidPatternException extends IllegalStateException {

        private final String pattern;
        private final String reason;

        InvalidPatternException(String pattern, String reason, Throwable cause) {
            super("-D" + SCENARIO_PROPERTY + "=" + pattern + " is not a valid glob: " + reason, cause);
            this.pattern = pattern;
            this.reason = reason;
        }

        public String pattern() {
            return pattern;
        }

        public String reason() {
            return reason;
        }
    }

    private static String stripExtension(String name) {
        if (name.endsWith(".yaml")) {
            return name.substring(0, name.length() - ".yaml".length());
        }
        if (name.endsWith(".yml")) {
            return name.substring(0, name.length() - ".yml".length());
        }
        return name;
    }
}
