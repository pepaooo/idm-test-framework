package com.idm.test.engine;

import com.idm.test.engine.i18n.KeyedArgumentException;
import com.idm.test.engine.spi.Message;
import com.idm.test.utils.data.PasswordRules;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Reads a fixture's {@code password:} map into {@link PasswordRules} (ITF-78): a named policy, or
 * the default rules, with the properties written beside it overriding it.
 */
public final class PasswordRuleSpec {

    public static final String POLICY = "policy";
    /** The properties a fixture's {@code password:} accepts. */
    public static final Set<String> KEYS = new LinkedHashSet<>(
            java.util.List.of("length", "upper", "lower", "digits", "symbols", "symbolSet", POLICY));

    private PasswordRuleSpec() {
    }

    /**
     * @param fixture  the fixture's name, for messages
     * @param spec     the fixture's {@code password:} map; null for the default rules
     * @param policies the named policies from the settings
     * @throws KeyedArgumentException on an unknown property, a number that is not an integer, an
     *                                unknown policy, or rules that cannot generate a password
     */
    public static PasswordRules resolve(String fixture, Map<String, Object> spec, Map<String, PasswordRules> policies) {
        if (spec == null) {
            return PasswordRules.DEFAULT;
        }
        for (String key : spec.keySet()) {
            if (!KEYS.contains(key)) {
                throw new KeyedArgumentException(Message.of("engine.fixture.password.unknownKey", fixture, key, KEYS));
            }
        }
        PasswordRules base = PasswordRules.DEFAULT;
        Object policy = spec.get(POLICY);
        if (policy != null) {
            base = policies.get(String.valueOf(policy));
            if (base == null) {
                throw new KeyedArgumentException(Message.of("engine.fixture.password.unknownPolicy",
                        fixture, String.valueOf(policy), new java.util.TreeSet<>(policies.keySet())));
            }
        }
        PasswordRules rules = new PasswordRules(
                integer(fixture, spec, "length", base.length()),
                integer(fixture, spec, "upper", base.upper()),
                integer(fixture, spec, "lower", base.lower()),
                integer(fixture, spec, "digits", base.digits()),
                integer(fixture, spec, "symbols", base.symbols()),
                spec.containsKey("symbolSet") ? String.valueOf(spec.get("symbolSet")) : base.symbolSet());
        rules.problem().ifPresent(problem -> {
            throw new KeyedArgumentException(problem(fixture, problem));
        });
        return rules;
    }

    /** Whether {@code message} says the rules cannot generate a password. */
    public static boolean isInvalidRules(Message message) {
        return java.util.Arrays.stream(PasswordRules.Problem.values())
                .anyMatch(problem -> problem("", problem).key().equals(message.key()));
    }

    /** The message for rules that cannot generate a password. */
    public static Message problem(String owner, PasswordRules.Problem problem) {
        String key = switch (problem) {
            case LENGTH_OUT_OF_RANGE -> "engine.fixture.password.invalid.LENGTH_OUT_OF_RANGE";
            case NEGATIVE_MINIMUM -> "engine.fixture.password.invalid.NEGATIVE_MINIMUM";
            case MINIMUMS_EXCEED_LENGTH -> "engine.fixture.password.invalid.MINIMUMS_EXCEED_LENGTH";
            case SYMBOL_SET_EMPTY -> "engine.fixture.password.invalid.SYMBOL_SET_EMPTY";
            case SYMBOL_SET_INVALID -> "engine.fixture.password.invalid.SYMBOL_SET_INVALID";
        };
        return Message.of(key, owner, PasswordRules.MIN_LENGTH, PasswordRules.MAX_LENGTH);
    }

    private static int integer(String fixture, Map<String, Object> spec, String key, int fallback) {
        Object value = spec.get(key);
        if (value == null) {
            return fallback;
        }
        if (value instanceof Integer i) {
            return i;
        }
        if (value instanceof Long l && l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) {
            return l.intValue();
        }
        throw new KeyedArgumentException(Message.of("engine.fixture.password.notInteger", fixture, key, value));
    }
}
