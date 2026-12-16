package com.idm.test.engine.expr;

/**
 * Stands in for the library's functions in one evaluation (ITF-97): {@link ExpressionEvaluator} binds each library
 * function name to a Java function that hands the call here instead of running the library's own definition in
 * the expression's sandbox. The expression itself still runs in the pure sandbox.
 */
@FunctionalInterface
public interface FunctionBridge {

    /**
     * Runs one call of library function {@code function}.
     *
     * @param args the arguments as the expression passed them (Rhino values, not yet converted)
     * @return the result as a plain Java value (String, Double, Boolean, Map, List or null)
     * @throws ExpressionEvaluator.ExpressionException when the call failed or was refused; the expression fails
     *                                                 with it, and JavaScript cannot catch it
     */
    Object call(String function, Object[] args);
}
