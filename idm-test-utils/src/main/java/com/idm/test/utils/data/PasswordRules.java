package com.idm.test.utils.data;

import java.util.Optional;

/**
 * The rules a generated password follows (ITF-78).
 *
 * @param length    total characters, 4 to 128
 * @param upper     the minimum number of upper-case letters; 0 means they may still appear
 * @param lower     the minimum number of lower-case letters; 0 means they may still appear
 * @param digits    the minimum number of digits; 0 means they may still appear
 * @param symbols   the minimum number of symbols; 0 means no symbols at all
 * @param symbolSet the symbols allowed: printable ASCII, no letters, digits or spaces
 */
public record PasswordRules(int length, int upper, int lower, int digits, int symbols, String symbolSet) {

    public static final int MIN_LENGTH = 4;
    public static final int MAX_LENGTH = 128;

    /** Today's password: 16 characters with one of each kind, so it meets AD's default complexity. */
    public static final PasswordRules DEFAULT = new PasswordRules(16, 1, 1, 1, 1, "!#$%&*@^");

    /** What makes a rule set unusable, in the order {@link #problem} checks them. */
    public enum Problem {
        LENGTH_OUT_OF_RANGE, NEGATIVE_MINIMUM, MINIMUMS_EXCEED_LENGTH, SYMBOL_SET_EMPTY, SYMBOL_SET_INVALID
    }

    /** The first problem with these rules, or empty when a password can be generated from them. */
    public Optional<Problem> problem() {
        if (length < MIN_LENGTH || length > MAX_LENGTH) {
            return Optional.of(Problem.LENGTH_OUT_OF_RANGE);
        }
        if (upper < 0 || lower < 0 || digits < 0 || symbols < 0) {
            return Optional.of(Problem.NEGATIVE_MINIMUM);
        }
        if ((long) upper + lower + digits + symbols > length) {
            return Optional.of(Problem.MINIMUMS_EXCEED_LENGTH);
        }
        if (symbols > 0 && (symbolSet == null || symbolSet.isEmpty())) {
            return Optional.of(Problem.SYMBOL_SET_EMPTY);
        }
        if (symbolSet != null && !symbolSet.chars().allMatch(PasswordRules::isSymbol)) {
            return Optional.of(Problem.SYMBOL_SET_INVALID);
        }
        return Optional.empty();
    }

    private static boolean isSymbol(int c) {
        return c >= 0x21 && c <= 0x7E && !Character.isLetterOrDigit(c);
    }
}
