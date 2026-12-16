package com.idm.test.engine.expr;

import com.idm.test.engine.spi.Evidence;
import org.mozilla.javascript.BaseFunction;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.NativeObject;
import org.mozilla.javascript.ScriptRuntime;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;

/**
 * The {@code console} a library function sees.
 * <p>
 * In an expression its methods do nothing, so a function that logs still runs there: nothing is written
 * anywhere, because an expression computes a value and never performs an action. In a trusted call they
 * collect lines ({@link #capturing}), kept up to {@link Evidence#MAX_BODY_CHARS} characters.
 */
public final class ConsoleObject {

    private static final String[] METHODS = {"log", "info", "warn", "error", "debug"};

    /** The same note {@code EvidenceMasking.truncate} writes, so the evidence does not cut the text again. */
    private static final String TRUNCATED = "… [truncated, ";

    private final StringBuilder kept = new StringBuilder();
    private long dropped;

    private ConsoleObject() {
    }

    /** Defines a {@code console} whose methods do nothing. */
    static void defineIn(Context cx, Scriptable scope) {
        define(cx, scope, null);
    }

    /** Defines a {@code console} whose methods collect one line per call; {@link #text()} returns them. */
    public static ConsoleObject capturing(Context cx, Scriptable scope) {
        ConsoleObject console = new ConsoleObject();
        define(cx, scope, console);
        return console;
    }

    /**
     * The lines so far, each ending in a newline, cut at {@link Evidence#MAX_BODY_CHARS} with a note of how
     * much was left out. Safe to call from another thread while the script still runs.
     */
    public synchronized String text() {
        return dropped == 0 ? kept.toString() : kept + TRUNCATED + dropped + " more characters]";
    }

    private synchronized void append(Object[] args) {
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < args.length; i++) {
            if (i > 0) {
                line.append(' ');
            }
            line.append(Context.toString(args[i]));
        }
        line.append('\n');
        int room = Math.max(0, Evidence.MAX_BODY_CHARS - kept.length());
        if (line.length() <= room) {
            kept.append(line);
        } else {
            kept.append(line, 0, room);
            dropped += line.length() - room;
        }
    }

    private static void define(Context cx, Scriptable scope, ConsoleObject sink) {
        NativeObject console = new NativeObject();
        ScriptRuntime.setBuiltinProtoAndParent(console, scope, org.mozilla.javascript.TopLevel.Builtins.Object);
        for (String method : METHODS) {
            BaseFunction function = new BaseFunction() {
                @Override
                public Object call(Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                    if (sink != null) {
                        sink.append(args);
                    }
                    return Context.getUndefinedValue();
                }

                @Override
                public String getFunctionName() {
                    return method;
                }
            };
            ScriptRuntime.setFunctionProtoAndParent(function, cx, scope);
            ScriptableObject.defineProperty(console, method, function, ScriptableObject.DONTENUM);
        }
        ScriptableObject.defineProperty(scope, "console", console, ScriptableObject.DONTENUM);
    }
}
