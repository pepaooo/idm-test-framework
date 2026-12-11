package com.idm.test.utils.data;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Password rules for generated passwords (ITF-78)")
class PasswordRulesTest {

    private final TestDataGenerator generator = new TestDataGenerator();

    private static long count(String text, String allowed) {
        return text.chars().filter(c -> allowed.indexOf(c) >= 0).count();
    }

    @Test
    @DisplayName("No rules gives today's password: 16 characters, each kind, symbols from !#$%&*@^")
    void testDefaultMatchesTodaysPassword() {
        for (int i = 0; i < 200; i++) {
            String password = generator.generatePassword();
            assertThat(password).hasSize(16).matches("[A-Za-z0-9!#$%&*@^]+");
            assertThat(password).containsPattern("[A-Z]").containsPattern("[a-z]").containsPattern("[0-9]")
                    .containsPattern("[!#$%&*@^]");
        }
        assertThat(PasswordRules.DEFAULT).isEqualTo(new PasswordRules(16, 1, 1, 1, 1, "!#$%&*@^"));
    }

    @Test
    @DisplayName("Every minimum is met, and symbols come only from the symbol set")
    void testMinimumsAreMet() {
        PasswordRules rules = new PasswordRules(12, 2, 0, 3, 2, "@#");
        for (int i = 0; i < 200; i++) {
            String password = generator.generatePassword(rules);
            assertThat(password).hasSize(12).matches("[A-Za-z0-9@#]+");
            assertThat(password.chars().filter(Character::isUpperCase).count()).isGreaterThanOrEqualTo(2);
            assertThat(password.chars().filter(Character::isDigit).count()).isGreaterThanOrEqualTo(3);
            assertThat(count(password, "@#")).isGreaterThanOrEqualTo(2);
        }
    }

    @Test
    @DisplayName("symbols: 0 means no symbols at all")
    void testZeroSymbolsMeansNone() {
        PasswordRules rules = new PasswordRules(20, 1, 1, 1, 0, "!#");
        for (int i = 0; i < 200; i++) {
            assertThat(generator.generatePassword(rules)).hasSize(20).matches("[A-Za-z0-9]+");
        }
    }

    @Test
    @DisplayName("A quote and a backslash are usable symbols")
    void testQuoteAndBackslashSymbols() {
        PasswordRules rules = new PasswordRules(8, 0, 0, 0, 8, "\"\\");
        assertThat(rules.problem()).isEmpty();
        for (int i = 0; i < 50; i++) {
            String password = generator.generatePassword(rules);
            assertThat(password).hasSize(8);
            assertThat(count(password, "\"\\")).isEqualTo(8);
        }
    }

    @Test
    @DisplayName("Invalid rules name their first problem")
    void testProblems() {
        assertThat(new PasswordRules(3, 1, 1, 1, 0, "!").problem()).contains(PasswordRules.Problem.LENGTH_OUT_OF_RANGE);
        assertThat(new PasswordRules(129, 1, 1, 1, 1, "!").problem()).contains(PasswordRules.Problem.LENGTH_OUT_OF_RANGE);
        assertThat(new PasswordRules(16, -1, 1, 1, 1, "!").problem()).contains(PasswordRules.Problem.NEGATIVE_MINIMUM);
        assertThat(new PasswordRules(4, 2, 2, 1, 0, "!").problem()).contains(PasswordRules.Problem.MINIMUMS_EXCEED_LENGTH);
        assertThat(new PasswordRules(16, 1, 1, 1, 1, "").problem()).contains(PasswordRules.Problem.SYMBOL_SET_EMPTY);
        assertThat(new PasswordRules(16, 1, 1, 1, 1, null).problem()).contains(PasswordRules.Problem.SYMBOL_SET_EMPTY);
        for (String bad : new String[]{"a!", "1!", " !", "é"}) {
            assertThat(new PasswordRules(16, 1, 1, 1, 1, bad).problem()).as(bad)
                    .contains(PasswordRules.Problem.SYMBOL_SET_INVALID);
        }
        assertThat(new PasswordRules(16, 1, 1, 1, 0, "").problem()).isEmpty();
        assertThat(new PasswordRules(4, 0, 0, 0, 0, "").problem()).isEmpty();
    }

    @Test
    @DisplayName("Invalid rules refuse to generate")
    void testInvalidRulesRefuseToGenerate() {
        assertThatThrownBy(() -> generator.generatePassword(new PasswordRules(3, 1, 1, 1, 0, "!")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
