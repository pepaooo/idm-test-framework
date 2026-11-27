package com.idm.test.engine.spi;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * What one step occurrence remembers across its {@code wait:} attempts: counters by name. The
 * engine gives each step and each cleanup entry a fresh one, and every attempt of that step's wait
 * the same one. {@code ldap.verify} counts its wrong-password logins here, so a waiting check
 * cannot lock an account out (ITF-33).
 */
public final class StepMemory {

    private final ConcurrentMap<String, Integer> counters = new ConcurrentHashMap<>();

    /** Adds one to {@code key}'s counter and returns the new value (1 the first time). */
    public int increment(String key) {
        return counters.merge(key, 1, Integer::sum);
    }

    /** {@code key}'s counter; 0 when never incremented. */
    public int get(String key) {
        return counters.getOrDefault(key, 0);
    }
}
