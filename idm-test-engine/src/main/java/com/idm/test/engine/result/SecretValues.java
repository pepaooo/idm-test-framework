package com.idm.test.engine.result;

import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The secret values a run has met so far (ITF-33): passwords the {@code random-user} generator
 * made, and every value a step was given under a secret-looking key ({@link Secrets#isSecret}).
 * They are masked by value wherever they appear, whatever key carries them, so a password sent to
 * IdM in a body field called {@code newValue} is hidden too. Key-name masking cannot see that.
 * Thread-safe: steps of a run may resolve on several threads.
 */
public final class SecretValues {

    /** Shorter values are not masked: replacing them everywhere would garble unrelated text. */
    public static final int MIN_LENGTH = 4;
    public static final String MASK = "****";

    private final Set<String> values = ConcurrentHashMap.newKeySet();

    public void add(String value) {
        if (value != null && value.length() >= MIN_LENGTH) {
            values.add(value);
        }
    }

    /** The values, longest first, so a value that contains another is replaced whole. */
    public List<String> values() {
        return values.stream().sorted(Comparator.comparingInt(String::length).reversed()).toList();
    }

    /** {@code text} with each value replaced by {@value #MASK}; null stays null. */
    public String mask(String text) {
        if (text == null || values.isEmpty()) {
            return text;
        }
        String masked = text;
        for (String value : values()) {
            masked = masked.replace(value, MASK);
        }
        return masked;
    }
}
