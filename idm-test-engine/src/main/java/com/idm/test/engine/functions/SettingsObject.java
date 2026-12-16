package com.idm.test.engine.functions;

import org.mozilla.javascript.ScriptableObject;
import org.mozilla.javascript.Scriptable;

import java.util.Map;

/**
 * The {@code settings} a library function sees: {@code idm.test.functions.settings}, secrets resolved.
 * <p>
 * Read-only: assigning, adding or deleting does nothing. The values are not stored as JS properties, so every
 * way of reading one goes through {@link #get}, which only library code passes ({@link JavaGuard}); a
 * scenario expression that reaches the object still cannot read a value from it.
 */
final class SettingsObject extends ScriptableObject {

    private final transient Map<String, String> values;
    private final transient JavaGuard guard;

    SettingsObject(Map<String, String> values, JavaGuard guard) {
        this.values = values;
        this.guard = guard;
    }

    @Override
    public String getClassName() {
        return "Object";
    }

    @Override
    public Object get(String name, Scriptable start) {
        guard.requireLibraryFrame();
        String value = values.get(name);
        return value != null ? value : super.get(name, start);
    }

    @Override
    public boolean has(String name, Scriptable start) {
        return values.containsKey(name) || super.has(name, start);
    }

    @Override
    public void put(String name, Scriptable start, Object value) {
        // Read-only.
    }

    @Override
    public void put(int index, Scriptable start, Object value) {
        // Read-only.
    }

    @Override
    public void delete(String name) {
        // Read-only.
    }

    @Override
    public Object[] getIds() {
        return values.keySet().toArray();
    }

    @Override
    public String toString() {
        return "settings" + values.keySet();
    }
}
