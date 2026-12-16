package com.idm.test.engine.functions;

import com.idm.test.engine.expr.ConsoleObject;
import com.idm.test.engine.expr.JsValues;
import com.idm.test.engine.spi.Message;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.ContextFactory;
import org.mozilla.javascript.Function;
import org.mozilla.javascript.RhinoException;
import org.mozilla.javascript.ScriptRuntime;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;
import org.mozilla.javascript.Undefined;
import org.mozilla.javascript.WrappedException;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Runs library functions as trusted code: the body of a {@code function.call} step, and a {@code js:{ }}
 * value in an action field.
 * <p>
 * Each call or evaluation runs in a fresh Rhino Context and a fresh scope, on a new daemon thread named
 * {@code idmtest-function-<name>}. The script sees the library, a read-only {@code settings}, a
 * {@code console} whose lines are captured, the classes of the allow-list, and every class inside the
 * run's JARs. Only library code gets Java and {@code settings}: the expression of a {@code js:{ }} value is
 * scenario code, outside the approved library, and is refused them as in pure mode ({@link JavaGuard}).
 * There is no instruction budget: the timeout replaces it. Pure JavaScript past its deadline is
 * stopped by the instruction observer; a blocking Java call may not stop, so at the timeout the thread is
 * interrupted and, if it is still alive 100ms later, left running and recorded in {@link AbandonedCalls}.
 * While such a call lives, every new call fails at once.
 * <p>
 * Callers check {@link FunctionEnvironment#approved()} before they hand it trusted work (and pick pure mode
 * otherwise); as defence in depth this class also refuses an unapproved environment
 * ({@code engine.function.notApproved}) before anything runs.
 */
public final class TrustedEvaluator {

    /** How often, in Rhino instructions, the deadline is checked. */
    private static final int DEADLINE_CHECK_INTERVAL = 10_000;

    /** How long a timed-out thread may take to end before it is abandoned. */
    private static final Duration GRACE = Duration.ofMillis(100);

    /** Frames a trusted call may nest; endless recursion stops here rather than filling the heap until the timeout. */
    private static final int MAX_STACK_DEPTH = 10_000;

    private static final String DEADLINE = "idmtest.deadline";

    private static final ContextFactory FACTORY = new DeadlineContextFactory();

    private final FunctionEnvironment environment;
    private final ClassLoader scriptLoader;

    public TrustedEvaluator(FunctionEnvironment environment) {
        this.environment = environment;
        this.scriptLoader = environment.jars() == null ? null : new ScriptLoader(environment.jars());
    }

    /**
     * Calls library function {@code function} with {@code args}, converted to native JS values.
     *
     * @param timeout how long it may run; null for the environment's default
     */
    public TrustedResult call(String function, List<Object> args, Duration timeout) {
        return run(function, function, timeout, (cx, scope) -> {
            Object target = ScriptableObject.getProperty(scope, function);
            if (!(target instanceof Function callable)) {
                throw ScriptRuntime.notFunctionError(target, function);
            }
            Object[] jsArgs = new Object[args.size()];
            for (int i = 0; i < jsArgs.length; i++) {
                jsArgs[i] = JsValues.toJs(cx, scope, args.get(i));
            }
            return callable.call(cx, scope, scope, jsArgs);
        });
    }

    /**
     * Evaluates {@code expression} as trusted code, with the scenario {@code variables} by name.
     *
     * @param timeout how long it may run; null for the environment's default
     */
    public TrustedResult evaluate(String expression, Map<String, Object> variables, Duration timeout) {
        return run(expression, "expression", timeout, (cx, scope) -> {
            variables.forEach((name, value) ->
                    ScriptableObject.putProperty(scope, name, JsValues.toJs(cx, scope, value)));
            return cx.evaluateString(scope, expression, "expression", 1, null);
        });
    }

    @FunctionalInterface
    private interface Body {
        Object run(Context cx, Scriptable scope);
    }

    /** What the worker thread produced. */
    private record Outcome(Object value, boolean returnedNothing, boolean timedOut, Message error, String location) {
    }

    private TrustedResult run(String label, String threadName, Duration timeout, Body body) {
        if (!environment.approved()) {
            return new TrustedResult(null, false, "", 0, false, Message.of("engine.function.notApproved"), null);
        }
        Optional<AbandonedCalls.Abandoned> earlier = AbandonedCalls.current();
        if (earlier.isPresent()) {
            return new TrustedResult(null, false, "", 0, false, Message.of("engine.function.earlierStillRunning",
                    earlier.get().function(), earlier.get().runLabel()), null);
        }
        Duration limit = timeout != null ? timeout : environment.timeout();
        long start = System.nanoTime();
        long deadline = start + limit.toNanos();
        ConsoleHolder console = new ConsoleHolder();
        FutureTask<Outcome> task = new FutureTask<>(() -> work(label, body, deadline, console));
        Thread thread = Thread.ofPlatform().daemon(true).name("idmtest-function-" + threadName).unstarted(task);
        thread.start();

        Outcome outcome;
        try {
            outcome = task.get(limit.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            stop(thread, label);
            outcome = new Outcome(null, false, true, null, null);
        } catch (InterruptedException e) {
            stop(thread, label);
            Thread.currentThread().interrupt();
            outcome = new Outcome(null, false, true, null, null);
        } catch (ExecutionException e) {
            // work() catches every Throwable, so this means the task itself broke.
            outcome = threw(label, String.valueOf(e.getCause()), null);
        }
        long millis = Duration.ofNanos(System.nanoTime() - start).toMillis();
        Message error = outcome.timedOut() ? Message.of("engine.function.timedOut", label, text(limit)) : outcome.error();
        return new TrustedResult(outcome.value(), outcome.returnedNothing(), console.text(), millis,
                outcome.timedOut(), error, outcome.location());
    }

    private static Outcome threw(String label, String detail, String location) {
        return new Outcome(null, false, false,
                Message.of("engine.function.threw", label, detail, location == null ? "?" : location), location);
    }

    /** Interrupts a call past its timeout; abandons it if it has not ended within {@link #GRACE}. */
    private void stop(Thread thread, String label) {
        thread.interrupt();
        try {
            thread.join(GRACE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (thread.isAlive()) {
            AbandonedCalls.abandon(thread, label, environment.runLabel());
        }
    }

    private Outcome work(String label, Body body, long deadline, ConsoleHolder console) {
        JavaGuard guard = new JavaGuard(environment.javaClasses(), environment.jars());
        Context cx = FACTORY.enterContext();
        try {
            cx.putThreadLocal(DEADLINE, deadline);
            cx.setLanguageVersion(Context.VERSION_ES6);
            cx.setInterpretedMode(true);
            cx.setMaximumInterpreterStackDepth(MAX_STACK_DEPTH);
            if (scriptLoader != null) {
                cx.setApplicationClassLoader(scriptLoader);
            }
            cx.setClassShutter(guard);
            cx.setWrapFactory(guard.wrapFactory());
            Scriptable scope = cx.initStandardObjects();
            guard.guardGlobals(scope);
            defineSettings(scope, guard);
            console.set(ConsoleObject.capturing(cx, scope));
            environment.library().defineIn(cx, scope);

            Object result = body.run(cx, scope);
            if (guard.refused() != null) {
                // Refused, though the script went on (a finally block that returned, say).
                return new Outcome(null, false, false, guard.refused().message(), guard.refused().location());
            }
            if (result == null || result instanceof Undefined) {
                return new Outcome(null, true, false, null, null);
            }
            return new Outcome(JsValues.fromTrusted(result), false, false, null, null);
        } catch (DeadlinePassed e) {
            return new Outcome(null, false, true, null, null);
        } catch (JavaGuard.Refused e) {
            JavaGuard.Refused first = guard.refused() != null ? guard.refused() : e;
            return new Outcome(null, false, false, first.message(), first.location());
        } catch (JsValues.JsConversionException e) {
            return new Outcome(null, false, false, e.detail(), null);
        } catch (RhinoException e) {
            return threw(label, detail(e), JavaGuard.location(e));
        } catch (Throwable e) {
            // A Java error outside any script frame (a StackOverflowError deep in Java, say): report it, never
            // let it end the thread silently.
            return threw(label, String.valueOf(e), null);
        } finally {
            Context.exit();
        }
    }

    /** {@code settings}, read-only and readable only by library code; the name cannot be rebound. */
    private void defineSettings(Scriptable scope, JavaGuard guard) {
        SettingsObject settings = new SettingsObject(environment.settings(), guard);
        ScriptRuntime.setBuiltinProtoAndParent(settings, scope, org.mozilla.javascript.TopLevel.Builtins.Object);
        ScriptableObject.defineProperty(scope, "settings", settings,
                ScriptableObject.READONLY | ScriptableObject.PERMANENT | ScriptableObject.DONTENUM);
    }

    /** The JS error's text, or the Java exception's own message, passed through as it is. */
    private static String detail(RhinoException e) {
        if (e instanceof WrappedException wrapped) {
            Throwable cause = wrapped.getWrappedException();
            return cause.getMessage() != null ? cause.getMessage() : cause.getClass().getName();
        }
        return e.details();
    }

    /** A duration as a step's {@code timeout:} would write it: {@code 2m}, {@code 60s}, {@code 200ms}. */
    private static String text(Duration duration) {
        if (duration.toMillis() % 1000 != 0 || duration.isZero()) {
            return duration.toMillis() + "ms";
        }
        long seconds = duration.toSeconds();
        if (seconds % 3600 == 0) {
            return seconds / 3600 + "h";
        }
        return seconds % 60 == 0 ? seconds / 60 + "m" : seconds + "s";
    }

    /** Holds the console once the worker has made it, so the caller can read it even after a timeout. */
    private static final class ConsoleHolder {
        private volatile ConsoleObject console;

        void set(ConsoleObject console) {
            this.console = console;
        }

        String text() {
            ConsoleObject current = console;
            return current == null ? "" : current.text();
        }
    }

    /**
     * The loader Rhino resolves a script's package paths with: the run's JARs, whose parent is the platform
     * loader, plus Rhino's own classes, without which Rhino refuses the loader. The JAR classes are still
     * defined by the JAR loader, so code inside a JAR sees only the platform, never the framework.
     */
    private static final class ScriptLoader extends ClassLoader {

        private static final String RHINO = "org.mozilla.javascript.";

        private ScriptLoader(ClassLoader jars) {
            super("idmtest-functions", jars);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith(RHINO)) {
                return ContextFactory.class.getClassLoader().loadClass(name);
            }
            return super.loadClass(name, resolve);
        }
    }

    /** The deadline passed. An Error, so neither a script's {@code catch} nor its {@code finally} runs on. */
    private static final class DeadlinePassed extends Error {
        private DeadlinePassed() {
            super("deadline passed", null, false, false);
        }
    }

    /** Contexts with no instruction budget whose observer stops a script once its deadline has passed. */
    private static final class DeadlineContextFactory extends ContextFactory {

        @Override
        protected void onContextCreated(Context cx) {
            cx.setInstructionObserverThreshold(DEADLINE_CHECK_INTERVAL);
            super.onContextCreated(cx);
        }

        @Override
        protected void observeInstructionCount(Context cx, int instructionCount) {
            if (cx.getThreadLocal(DEADLINE) instanceof Long deadline && System.nanoTime() - deadline > 0) {
                throw new DeadlinePassed();
            }
        }
    }
}
