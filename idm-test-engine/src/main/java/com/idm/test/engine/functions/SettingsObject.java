package com.idm.test.engine.functions;

import org.mozilla.javascript.ScriptableObject;
import org.mozilla.javascript.Scriptable;

import java.util.Map;

/**
 * The {@code settings} a library function sees: {@code idm.test.functions.settings}, secrets resolved.
 * <p>
 * Read-only: assigning, adding or deleting does nothing, and {@link #toString} names the settings only.
 */
final class SettingsObject extends ScriptableObject {

    private final transient Map<String, String> values;
    SettingsObject(Map<String, String> values) {
        this.values = values;
    }

    @Override
    public String getClassName() {
        return "Object";
    }

    @Override
    public Object get(String name, Scriptable start) {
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
