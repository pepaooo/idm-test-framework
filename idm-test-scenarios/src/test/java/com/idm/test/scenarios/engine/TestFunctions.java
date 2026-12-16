package com.idm.test.scenarios.engine;

import com.idm.test.engine.functions.FunctionEnvironment;
import com.idm.test.engine.functions.FunctionLibrary;
import com.idm.test.engine.functions.JavaClassList;
import com.idm.test.wiring.FunctionSources;

import java.util.Map;

/**
 * The function library of the YAML corpus ({@code src/test/resources/functions}) and the environment the test
 * runners call it with. Like the command runners, they hold no user approvals, so they approve the test library
 * itself; the hash a real run computes lives in the runner.
 */
final class TestFunctions {

    static final String ROOT = "functions";
    static final String LIBRARY_HASH = "test-library";

    private static final FunctionLibrary LIBRARY = FunctionLibrary.load(FunctionSources.fromClasspath(ROOT));

    private TestFunctions() {
    }

    static FunctionLibrary library() {
        return LIBRARY;
    }

    static FunctionEnvironment environment() {
        return new FunctionEnvironment(LIBRARY, JavaClassList.of(JavaClassList.DEFAULT_PATTERNS), null, Map.of(),
                FunctionEnvironment.DEFAULT_TIMEOUT, LIBRARY_HASH, hash -> true, "test");
    }
}
