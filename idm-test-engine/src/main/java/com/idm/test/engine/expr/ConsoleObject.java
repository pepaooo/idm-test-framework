package com.idm.test.engine.expr;

import org.mozilla.javascript.BaseFunction;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.NativeObject;
import org.mozilla.javascript.ScriptRuntime;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;

/**
 * A {@code console} whose methods do nothing, so a library function that logs still runs in an
 * expression. Nothing is written anywhere: an expression computes a value and never performs an action.
 */
final class ConsoleObject {

    private static final String[] METHODS = {"log", "info", "warn", "error", "debug"};

    private ConsoleObject() {
    }

    static void defineIn(Context cx, Scriptable scope) {
        NativeObject console = new NativeObject();
        ScriptRuntime.setBuiltinProtoAndParent(console, scope, org.mozilla.javascript.TopLevel.Builtins.Object);
        for (String method : METHODS) {
            BaseFunction function = new BaseFunction() {
                @Override
                public Object call(Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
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
