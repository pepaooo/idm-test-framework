package com.idm.test.runner.functions.testjar;

/**
 * A class the tests pack into a JAR ({@code TestJars}) and put in a workspace's {@code functions/lib/}, where a
 * library function reaches it.
 */
public final class EmployeeIds {

    private EmployeeIds() {
    }

    public static String next(String prefix) {
        return prefix + "-0042";
    }
}
