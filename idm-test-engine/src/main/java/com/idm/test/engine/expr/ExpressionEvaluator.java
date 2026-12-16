package com.idm.test.engine.expr;

import com.idm.test.engine.functions.FunctionLibrary;
import com.idm.test.engine.i18n.Messages;
import com.idm.test.engine.result.SecretValues;
import com.idm.test.engine.spi.Explained;
import com.idm.test.engine.spi.Message;
import org.mozilla.javascript.BaseFunction;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.ContextFactory;
import org.mozilla.javascript.RhinoException;
import org.mozilla.javascript.ScriptRuntime;
import org.mozilla.javascript.ScriptStackElement;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;

import java.util.Map;
import java.util.Set;

/**
 * Evaluates one JavaScript expression against a set of scenario variables.
 * <p>
 * The governing rule is that <strong>expressions compute values, they never perform
 * actions</strong>. Every Java class is denied, so an expression cannot reach a connector, the
 * filesystem, the network or the clock's host process; and an instruction budget stops one that
 * never terminates. Steps remain the only things in a scenario that do anything, which is what
 * keeps a scenario's step list its complete execution order.
 * <p>
 * Expressions are plain ES6: standard JavaScript already covers date arithmetic,
 * capitalisation, padding, conditionals and JSON. The one addition is the three list helpers
 * ({@link #HELPERS}), global functions implemented in Java by {@link ListHelpers}; there is no
 * helper object. {@code encrypt(name, text)} (ITF-78) is the one helper that is not a list helper.
 */
public final class ExpressionEvaluator {

    /** Built-in functions every expression can call; scenario names may not reuse them. */
    public static final Set<String> HELPERS = Set.of("containsAll", "excludesAll", "sameMembers", EncryptHelper.NAME);

    /** Enough for any reasonable expression; a runaway loop exceeds it in milliseconds. */
    private static final int DEFAULT_INSTRUCTION_BUDGET = 100_000;

    /**
     * Frames an expression may nest before it is stopped. Deep enough for any reasonable
     * recursion; endless recursion reaches it long before the Java stack overflows. It sits
     * below the roughly 870 frames at which the default instruction budget would stop
     * recursion (Rhino charges about 100 units per call), so recursion gets its own message.
     */
    static final int MAX_STACK_DEPTH = 700;

    private final ContextFactory contextFactory;
    private final int instructionBudget;
    private final EncryptionKeys keys;
    private final SecretValues secrets;
    private final FunctionLibrary library;

    public ExpressionEvaluator() {
        this(DEFAULT_INSTRUCTION_BUDGET);
    }

    public ExpressionEvaluator(int instructionBudget) {
        this(instructionBudget, EncryptionKeys.empty(), new SecretValues());
    }

    /**
     * An evaluator whose {@code encrypt(name, text)} uses {@code keys}, and which adds every text it
     * encrypts and every result to {@code secrets} (ITF-78).
     */
    public ExpressionEvaluator(EncryptionKeys keys, SecretValues secrets) {
        this(DEFAULT_INSTRUCTION_BUDGET, keys, secrets);
    }

    /** An evaluator whose every expression can also call the functions of {@code library} (ITF-94). */
    public ExpressionEvaluator(EncryptionKeys keys, SecretValues secrets, FunctionLibrary library) {
        this(DEFAULT_INSTRUCTION_BUDGET, keys, secrets, library);
    }

    private ExpressionEvaluator(int instructionBudget, EncryptionKeys keys, SecretValues secrets) {
        this(instructionBudget, keys, secrets, FunctionLibrary.empty());
    }

    private ExpressionEvaluator(int instructionBudget, EncryptionKeys keys, SecretValues secrets,
                                FunctionLibrary library) {
        this.library = library;
        this.instructionBudget = instructionBudget;
        this.contextFactory = new BudgetedContextFactory(instructionBudget);
        this.keys = keys;
        this.secrets = secrets;
    }

    /** The functions every expression can call. */
    public FunctionLibrary library() {
        return library;
    }

    /**
     * @param expression a JavaScript expression; its final value is the result
     * @param variables  scenario variables, made available by name
     * @return a plain Java value — String, Double, Boolean, Map, List or null
     * @throws ExpressionException on a syntax error, a sandbox violation, an unknown variable,
     *                             an expression that exceeds its instruction budget or nests or
     *                             recurses deeper than {@link #MAX_STACK_DEPTH}, a result
     *                             that cannot be converted back to a plain Java value, or a
     *                             foreign Rhino Context already open on this thread
     */
    public Object evaluate(String expression, Map<String, Object> variables) {
        return evaluateExplained(expression, variables).value();
    }

    /**
     * Like {@link #evaluate}, plus the notes the list helpers recorded while the expression ran.
     *
     * @throws ExpressionException as {@link #evaluate} does, including for an expression that
     *                             nests or recurses too deeply
     */
    public Explained evaluateExplained(String expression, Map<String, Object> variables) {
        return evaluateExplained(expression, variables, null);
    }

    /**
     * Like {@link #evaluateExplained(String, Map)}, with each library function name bound to a function that
     * hands its calls to {@code bridge} (ITF-97). Everything else is as in pure use: the helpers, {@code encrypt},
     * the instruction budget and the recursion limit all apply, and no Java class is reachable.
     *
     * @param bridge where library calls go; null for the library's own definitions (pure use)
     * @throws ExpressionException as {@link #evaluate} does, and what {@code bridge} throws
     */
    public Explained evaluateExplained(String expression, Map<String, Object> variables, FunctionBridge bridge) {
        Context current = Context.getCurrentContext();
        if (current != null && current.getFactory() != contextFactory) {
            // A Context created by unrelated code (a different ExpressionEvaluator, or some other
            // Rhino use entirely) is already bound to this thread. Rhino permanently ties a
            // Context's instruction-budget callback to whichever ContextFactory created it
            // (Context#getFactory is a final field, set once at construction), so entering our
            // own factory here would just reuse that foreign Context and inherit ITS callback -
            // which does nothing, and the budget would silently never fire. Rather than trying to
            // dodge that on a separate thread (which was tried, and turned out to trade one hole
            // for two: Rhino honours no interrupt, so a stuck worker cannot be stopped on timeout,
            // and a worker that catches only RuntimeException lets an Error escape it silently as
            // a fabricated null result), fail fast instead: refuse to evaluate at all so the
            // caller finds out immediately, deterministically, and via the same exception type as
            // every other failure mode.
            throw new ExpressionException(Message.of("engine.expr.foreignContext", expression), null);
        }
        return doEvaluate(expression, variables, bridge);
    }

    /**
     * Checks that {@code expression} is syntactically valid JavaScript, without running it.
     * <p>
     * Compiling is the check: nothing here evaluates the expression, so this is safe to call
     * during scenario validation, before any step has run — the governing rule is that
     * expressions compute values and never perform actions, and validating must not itself be
     * an action. {@code ScenarioValidator} is the intended caller, alongside
     * {@link com.idm.test.engine.Interpolator#expressionBody(String)} for the structural checks
     * (embedded, unterminated, empty) that this method does not repeat.
     *
     * @param expression a JavaScript expression, as extracted from a {@code js:{ ... }} value
     * @throws ExpressionException on a syntax error or an expression nested too deeply to
     *                             compile, with the expression text in the message, or
     *                             a foreign Rhino Context already open on this thread (see
     *                             {@link #evaluate})
     */
    public void validate(String expression) {
        Context current = Context.getCurrentContext();
        if (current != null && current.getFactory() != contextFactory) {
            throw new ExpressionException(Message.of("engine.expr.foreignContextValidate", expression), null);
        }

        Context cx = contextFactory.enterContext();
        try {
            cx.setLanguageVersion(Context.VERSION_ES6);
            // compileString parses and never executes, which is exactly the "check, don't run"
            // this method promises: a syntax error throws here, and a well-formed expression's
            // compiled Script is simply discarded.
            cx.compileString(expression, "expression", 1, null);
        } catch (StackOverflowError e) {
            throw new ExpressionException(Message.of("engine.expr.tooDeepToCompile", expression), e);
        } catch (RuntimeException e) {
            throw new ExpressionException(Message.of("engine.expr.invalid", expression, e.getMessage()), e);
        } finally {
            Context.exit();
        }
    }

    private Explained doEvaluate(String expression, Map<String, Object> variables, FunctionBridge bridge) {
        Context cx = contextFactory.enterContext();
        ListHelpers helpers = null;
        EncryptHelper encrypt = null;
        try {
            // Belt and braces: onContextCreated only runs the first time a Context is created,
            // not on every reuse, so the threshold might not have been set for this particular
            // entry. Setting it again here is harmless when it already was.
            cx.setInstructionObserverThreshold(instructionBudget);
            cx.setLanguageVersion(Context.VERSION_ES6);

            // Interpreted mode makes recursion depth countable: Rhino stops an expression that
            // nests deeper than MAX_STACK_DEPTH with its own error instead of overflowing the
            // Java stack. The instruction budget still applies but counts work differently in
            // this mode, so slightly more work fits in it than before.
            cx.setInterpretedMode(true);
            cx.setMaximumInterpreterStackDepth(MAX_STACK_DEPTH);

            // A fresh scope per evaluation: nothing one expression defines is visible to the next.
            Scriptable scope = cx.initStandardObjects();

            // Deny every Java class before any user code runs, the library's top level included.
            cx.setClassShutter(className -> false);

            // The library first, so a scenario name or a built-in always wins over a function (the
            // validator refuses scenario names that would collide). Its top level runs here, inside
            // this Context, so it counts against the same instruction budget.
            library.defineIn(cx, scope);
            if (bridge != null) {
                // Replaces each definition, so library code calling another library function reaches the bridge too.
                for (String name : library.functionNames()) {
                    BridgedFunction function = new BridgedFunction(name, bridge);
                    function.setParentScope(scope);
                    function.setPrototype(ScriptableObject.getFunctionPrototype(scope));
                    ScriptableObject.putProperty(scope, name, function);
                }
            }
            ConsoleObject.defineIn(cx, scope);
            variables.forEach((name, value) ->
                    ScriptableObject.putProperty(scope, name, JsValues.toJs(cx, scope, value)));

            // The helpers are defined after the scenario's names, so they always mean the
            // built-ins; the validator refuses scenario names that would collide with them. Their
            // notes are collected in Java, out of the expression's reach.
            helpers = ListHelpers.defineIn(cx, scope);
            encrypt = EncryptHelper.defineIn(cx, scope, keys, secrets);

            Object value = JsValues.fromJs(cx.evaluateString(scope, expression, "expression", 1, null));
            return new Explained(value, helpers.notes());

        } catch (InstructionBudgetExceeded e) {
            throw new ExpressionException(Message.of("engine.expr.tooLong", expression), e);
        } catch (ExpressionException e) {
            throw e;
        } catch (StackOverflowError e) {
            // Recursion the interpreter cannot count, through Java, such as a getter that calls
            // a list helper on its own object. The stack has unwound by now; Context.exit() below
            // still runs, and the next evaluation gets a fresh scope.
            throw recursedTooDeeply(expression, e);
        } catch (RuntimeException e) {
            if (e instanceof org.mozilla.javascript.EvaluatorException
                    && String.valueOf(e.getMessage()).contains("Exceeded maximum stack depth")) {
                throw recursedTooDeeply(expression, e);
            }
            Message needsTrusted = functionNeedsTrusted(e);
            if (needsTrusted != null) {
                throw new ExpressionException(needsTrusted, e);
            }
            throw new ExpressionException(Message.of("engine.expr.failed", expression, cause(e, helpers == null ? null : helpers.failure(),
                    encrypt == null ? null : encrypt.failure())), e);
        } finally {
            Context.exit();
        }
    }

    /**
     * When the failure is a library function reaching for Java or {@code settings}, which only a
     * trusted call has: the message that names the function. Null otherwise, so an expression with
     * no library frame keeps its ordinary message.
     */
    private Message functionNeedsTrusted(RuntimeException e) {
        if (!(e instanceof RhinoException rhino)) {
            return null;
        }
        String text = String.valueOf(rhino.details());
        String what;
        if (text.contains("\"settings\" is not defined")) {
            what = "settings";
        } else if (text.contains("JavaPackage")) {
            what = "Java";
        } else {
            return null;
        }
        String fallback = null;
        for (ScriptStackElement frame : rhino.getScriptStack()) {
            if (frame.fileName == null || !frame.fileName.startsWith("functions/")) {
                continue;
            }
            String frameFile = frame.fileName.substring("functions/".length());
            if (frame.functionName != null && library.fileOf(frame.functionName).filter(frameFile::equals).isPresent()) {
                return Message.of("engine.expr.functionNeedsTrusted", frame.functionName, what);
            }
            if (fallback == null) {
                fallback = frame.functionName != null ? frame.functionName : frameFile;
            }
        }
        return fallback == null ? null : Message.of("engine.expr.functionNeedsTrusted", fallback, what);
    }

    private static ExpressionException recursedTooDeeply(String expression, Throwable cause) {
        return new ExpressionException(Message.of("engine.expr.recursed", expression), cause);
    }

    /**
     * Why an evaluation failed, as a message argument: a conversion problem by key; a list
     * helper's error by key, with the text JavaScript put around it unchanged; otherwise the
     * script engine's own text. The English is always exactly {@code e.getMessage()}.
     */
    private static Object cause(RuntimeException e, Message listFailure, Message encryptFailure) {
        if (e instanceof JsValues.JsConversionException conversion) {
            return conversion.detail();
        }
        String text = e.getMessage();
        Message failure = encryptFailure != null ? encryptFailure : listFailure;
        if (failure != null && text != null) {
            String english = Messages.english(failure);
            int at = text.indexOf(english);
            if (at >= 0) {
                return Message.of("engine.text.around", text.substring(0, at), failure,
                        text.substring(at + english.length()));
            }
        }
        return text;
    }

    /**
     * Stops an expression that exceeds its instruction budget.
     */
    private static final class BudgetedContextFactory extends ContextFactory {

        private final int budget;

        private BudgetedContextFactory(int budget) {
            this.budget = budget;
        }

        @Override
        protected void onContextCreated(Context cx) {
            cx.setInstructionObserverThreshold(budget);
            super.onContextCreated(cx);
        }

        @Override
        protected void observeInstructionCount(Context cx, int instructionCount) {
            throw new InstructionBudgetExceeded();
        }
    }

    /** A library function name in a bridged evaluation: hands each call to the bridge, and converts its result. */
    private static final class BridgedFunction extends BaseFunction {

        private final String name;
        private final transient FunctionBridge bridge;

        private BridgedFunction(String name, FunctionBridge bridge) {
            this.name = name;
            this.bridge = bridge;
        }

        @Override
        public String getFunctionName() {
            return name;
        }

        @Override
        public Object call(Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
            return JsValues.toJs(cx, scope, bridge.call(name, args));
        }

        @Override
        public Scriptable construct(Context cx, Scriptable scope, Object[] args) {
            throw ScriptRuntime.typeErrorById("msg.not.ctor", name);
        }
    }

    /** Internal signal; callers see an ExpressionException. */
    private static final class InstructionBudgetExceeded extends RuntimeException {
        private InstructionBudgetExceeded() {
            super("instruction budget exceeded");
        }
    }

    /**
     * An expression could not be evaluated. The message always includes the expression text,
     * because the reader is often not a programmer.
     */
    public static class ExpressionException extends RuntimeException {

        private final transient Message detail;

        public ExpressionException(String message, Throwable cause) {
            super(message, cause);
            this.detail = null;
        }

        public ExpressionException(Message detail, Throwable cause) {
            super(Messages.english(detail), cause);
            this.detail = detail;
        }

        /** The problem by key, so it can be shown in the run's language; null when given as text. */
        public Message detail() {
            return detail;
        }
    }
}
