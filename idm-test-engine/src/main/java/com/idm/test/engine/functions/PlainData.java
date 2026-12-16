package com.idm.test.engine.functions;

import org.mozilla.javascript.Function;
import org.mozilla.javascript.Scriptable;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What may cross into a trusted call as an argument: text, numbers, booleans, null, and lists and maps (with
 * text keys) of those, recursively. Nothing that carries code or reaches Java (a JS function or object, a Java
 * object) is plain data.
 */
final class PlainData {

    /** Deeper values are left to {@code JsValues.toJs}, which refuses them with its own message. */
    private static final int MAX_DEPTH = 100;

    /** Stands for a null map key, which is not text. */
    private static final Object NULL_KEY = new Object();

    private PlainData() {
    }

    /** The first part of {@code value} that is not plain data (a value, or a map key); null when it all is. */
    static Object firstNotPlain(Object value) {
        return firstNotPlain(value, Collections.newSetFromMap(new IdentityHashMap<>()), 0);
    }

    private static Object firstNotPlain(Object value, Set<Object> seen, int depth) {
        if (value == null || value instanceof String || value instanceof Number || value instanceof Boolean) {
            return null;
        }
        if (value instanceof Scriptable) {
            // A Rhino object can be a List or Map too (NativeArray, NativeObject): it is still not plain data.
            return value;
        }
        if (!(value instanceof List<?>) && !(value instanceof Map<?, ?>)) {
            return value;
        }
        if (depth > MAX_DEPTH || !seen.add(value)) {
            return null;
        }
        if (value instanceof List<?> list) {
            for (Object item : list) {
                Object found = firstNotPlain(item, seen, depth + 1);
                if (found != null) {
                    return found;
                }
            }
            return null;
        }
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
            if (!(entry.getKey() instanceof String)) {
                return entry.getKey() == null ? NULL_KEY : entry.getKey();
            }
            Object found = firstNotPlain(entry.getValue(), seen, depth + 1);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /** What {@code value} is, for the message: {@code JavaScript function}, or a Java class name. */
    static String describe(Object value) {
        if (value == NULL_KEY) {
            return "null map key";
        }
        if (value instanceof Function) {
            return "JavaScript function";
        }
        if (value instanceof Scriptable scriptable) {
            return "JavaScript " + scriptable.getClassName();
        }
        return value.getClass().getName();
    }
}
