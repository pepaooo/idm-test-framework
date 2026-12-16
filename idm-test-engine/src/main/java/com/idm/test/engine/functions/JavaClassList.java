package com.idm.test.engine.functions;

import java.util.List;

/**
 * The Java classes a trusted function may name: {@code idm.test.functions.java-classes}. Each pattern is an
 * exact class name or {@code package.*}, where {@code *} matches exactly one package level.
 * <p>
 * This is a guardrail, not a sandbox: it states what a library is meant to reach, and a script that names
 * another class fails with a clear message. The approval of the library is the security wall.
 */
public final class JavaClassList {

    /** The list used when the settings name none. Setting the list replaces it. */
    public static final List<String> DEFAULT_PATTERNS = List.of(
            "java.lang.String", "java.lang.Math", "java.lang.Integer", "java.lang.Long", "java.lang.Double",
            "java.lang.Boolean", "java.lang.StringBuilder",
            "java.util.*", "java.text.*", "java.time.*", "java.time.format.*", "java.math.*",
            "java.util.regex.*", "java.nio.charset.*", "java.security.MessageDigest",
            "javax.naming.*", "javax.naming.directory.*",
            "java.net.http.*");

    private final List<String> patterns;

    private JavaClassList(List<String> patterns) {
        this.patterns = patterns;
    }

    /** @throws IllegalArgumentException for a pattern that is not a class name or {@code package.*} */
    public static JavaClassList of(List<String> patterns) {
        for (String pattern : patterns) {
            if (!valid(pattern)) {
                throw new IllegalArgumentException("not a class name or package.* pattern: '" + pattern + "'");
            }
        }
        return new JavaClassList(List.copyOf(patterns));
    }

    /**
     * Whether a script may name {@code classOrPackageName}: a listed class, a class directly in a listed
     * package, or a package on the way to one of those (so {@code Packages.java.util} can be walked).
     */
    public boolean allows(String classOrPackageName) {
        for (String pattern : patterns) {
            String base = pattern.endsWith(".*") ? pattern.substring(0, pattern.length() - 2) : pattern;
            if (base.equals(classOrPackageName) || base.startsWith(classOrPackageName + ".")) {
                return true;
            }
            if (pattern.endsWith(".*")) {
                int dot = classOrPackageName.lastIndexOf('.');
                if (dot > 0 && classOrPackageName.substring(0, dot).equals(base)) {
                    return true;
                }
            }
        }
        return false;
    }

    public List<String> patterns() {
        return patterns;
    }

    private static boolean valid(String pattern) {
        if (pattern == null || pattern.isEmpty()) {
            return false;
        }
        String name = pattern.endsWith(".*") ? pattern.substring(0, pattern.length() - 2) : pattern;
        for (String segment : name.split("\\.", -1)) {
            if (segment.isEmpty() || !Character.isJavaIdentifierStart(segment.charAt(0))
                    || !segment.chars().allMatch(Character::isJavaIdentifierPart)) {
                return false;
            }
        }
        return true;
    }
}
