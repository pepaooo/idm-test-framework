package com.idm.test.engine.functions;

import com.idm.test.engine.expr.ExpressionEvaluator;
import com.idm.test.engine.expr.ExpressionEvaluator.ExpressionException;
import com.idm.test.engine.expr.FunctionBridge;
import com.idm.test.engine.expr.JsValues;
import com.idm.test.engine.i18n.Messages;
import com.idm.test.engine.spi.FunctionEvidence;
import com.idm.test.engine.spi.Message;
import org.mozilla.javascript.Function;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.Undefined;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Library function calls from the {@code js:{ }} values of one step's action fields (ITF-97).
 * <p>
 * <strong>The expression never runs as trusted code.</strong> It is evaluated by the pure
 * {@link ExpressionEvaluator}, with its helpers, {@code encrypt}, instruction budget and recursion limit. When the
 * library is approved, each library function name in it is a bridge: a call converts its arguments to plain data,
 * runs the function through {@link TrustedEvaluator#call}, records one {@link FunctionEvidence} in {@link #calls},
 * and returns the plain result. Nothing but plain data crosses either way.
 * <p>
 * An unapproved library keeps the library's pure definitions, so a pure function still works and a Java one is
 * refused ({@code engine.expr.functionNotApproved}). A pure place (an assertion, a deferred check, a description)
 * passes no {@code TrustedFields} at all, and a Java function there is refused with
 * {@code engine.expr.functionInCheck}.
 *
 * @param evaluator   runs each bridged call
 * @param environment what the calls run with; decides whether the library is approved
 * @param calls       where each call's evidence is added, in call order; the engine attaches it to the step
 * @param results     each successful call's field and returned value, unmasked, in call order: only for the engine
 *                    to learn secret values from (a call for a {@code password} field), never reported
 */
public record TrustedFields(TrustedEvaluator evaluator, FunctionEnvironment environment,
                            List<FunctionEvidence> calls, List<Map.Entry<String, Object>> results) {

    private static final String NEEDS_TRUSTED = "engine.expr.functionNeedsTrusted";

    /** Fields of one step: a fresh, empty list of calls. */
    public static TrustedFields forStep(TrustedEvaluator evaluator, FunctionEnvironment environment) {
        return new TrustedFields(evaluator, environment, new ArrayList<>(), new ArrayList<>());
    }

    /**
     * Evaluates {@code body}, the expression of the value {@code source} in field {@code field}.
     *
     * @param trusted the step's trusted fields; null in a pure place
     * @throws ExpressionException as the evaluator does; in a pure place or with an unapproved library, a library
     *                             function's Java refusal re-keyed to say why; with an approved library, any failure
     *                             wrapped as {@code engine.expr.inField}, naming the field
     */
    public static Object evaluate(String source, String body, Map<String, Object> scope,
                                  ExpressionEvaluator evaluator, TrustedFields trusted, String field) {
        if (trusted == null) {
            try {
                return evaluator.evaluate(body, scope);
            } catch (ExpressionException e) {
                throw rekeyed(e, "engine.expr.functionInCheck");
            }
        }
        if (!trusted.environment.approved()) {
            try {
                return evaluator.evaluate(body, scope);
            } catch (ExpressionException e) {
                throw rekeyed(e, "engine.expr.functionNotApproved");
            }
        }
        try {
            return evaluator.evaluateExplained(body, scope, trusted.bridge(field, source)).value();
        } catch (ExpressionException e) {
            Object detail = e.detail() != null ? e.detail() : e.getMessage();
            throw new ExpressionException(Message.of("engine.expr.inField", field, detail), e);
        }
    }

    /**
     * {@code e} again, with a library function's Java refusal ({@code engine.expr.functionNeedsTrusted}) given
     * as {@code key} with the function's name; any other failure unchanged.
     */
    public static ExpressionException rekeyed(ExpressionException e, String key) {
        if (e.detail() == null || !NEEDS_TRUSTED.equals(e.detail().key())) {
            return e;
        }
        return new ExpressionException(Message.of(key, e.detail().args().get(0)), e);
    }

    /** The bridge for one field: each call runs trusted and is recorded with the field and its expression. */
    private FunctionBridge bridge(String field, String source) {
        return (function, jsArgs) -> {
            List<Object> args = new ArrayList<>(jsArgs.length);
            for (int i = 0; i < jsArgs.length; i++) {
                args.add(plain(function, i, jsArgs[i]));
            }
            TrustedResult result = evaluator.call(function, args, environment.timeout());
            Message error = result.error();
            calls.add(FunctionEvidence.called(function, environment.library().fileOf(function).orElse(null),
                    environment.library().parameterNames(function), args, result.value(), result.log(),
                    result.durationMillis(), result.timedOut(), error == null ? null : Messages.english(error),
                    result.location(), environment.libraryHash()).inField(field, source));
            if (error != null) {
                throw new ExpressionException(error, null);
            }
            results.add(new AbstractMap.SimpleImmutableEntry<>(field, result.value()));
            return result.value();
        };
    }

    /** Argument {@code index} as plain data, or the call refused ({@code engine.function.argNotPlain}). */
    private static Object plain(String function, int index, Object jsArg) {
        try {
            return JsValues.fromJs(jsArg);
        } catch (JsValues.JsConversionException e) {
            String what = jsArg instanceof Undefined ? "undefined value"
                    : jsArg instanceof Function || jsArg instanceof Scriptable ? PlainData.describe(jsArg)
                    : jsArg.getClass().getName();
            throw new ExpressionException(Message.of("engine.function.argNotPlain", function, index + 1, what), e);
        }
    }
}
