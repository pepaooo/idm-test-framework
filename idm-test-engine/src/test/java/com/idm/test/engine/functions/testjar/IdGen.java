package com.idm.test.engine.functions.testjar;

/**
 * A class the tests pack into a JAR ({@code TestJars}) and load through a function's JAR class loader, as a
 * workspace's {@code functions/lib/*.jar} would be.
 */
public final class IdGen {

    private IdGen() {
    }

    public static String next(String prefix) {
        return prefix + "-0001";
    }

    /** "visible" when the framework's classes can be loaded from inside the JAR, else the exception's name. */
    public static String frameworkVisibility() {
        try {
            Class.forName("com.idm.test.engine.ScenarioEngine");
            return "visible";
        } catch (ClassNotFoundException e) {
            return e.getClass().getSimpleName();
        }
    }
}
