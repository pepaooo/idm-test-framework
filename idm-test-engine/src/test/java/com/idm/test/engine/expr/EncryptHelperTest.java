package com.idm.test.engine.expr;

import com.idm.test.engine.ScenarioValidator;
import com.idm.test.engine.ValidationException;
import com.idm.test.engine.model.FixtureSpec;
import com.idm.test.engine.model.Scenario;
import com.idm.test.engine.model.StepSpec;
import com.idm.test.engine.result.SecretValues;
import com.idm.test.engine.spi.StepOutcome;
import com.idm.test.engine.spi.StepType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("encrypt(): AES-GCM in expressions (ITF-78)")
class EncryptHelperTest {

    private static final byte[] KEY = new byte[32];

    static {
        for (int i = 0; i < KEY.length; i++) {
            KEY[i] = (byte) (i * 7 + 3);
        }
    }

    private static final String KEY_BASE64 = Base64.getEncoder().encodeToString(KEY);

    private final SecretValues secrets = new SecretValues();
    private final ExpressionEvaluator evaluator = new ExpressionEvaluator(
            EncryptionKeys.of(Map.of("usermgmt", EncryptionKeys.key(KEY_BASE64, null, null))), secrets);

    private static String decrypt(String encoded, int nonceLength, int tagBits) throws Exception {
        byte[] all = Base64.getDecoder().decode(encoded);
        byte[] nonce = Arrays.copyOfRange(all, 0, nonceLength);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(KEY, "AES"), new GCMParameterSpec(tagBits, nonce));
        return new String(cipher.doFinal(all, nonceLength, all.length - nonceLength), StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("The result is Base64 of nonce, ciphertext and tag, and decrypts with the same key")
    void testRoundTrip() throws Exception {
        String encrypted = (String) evaluator.evaluate("encrypt('usermgmt', 'S3cret!')", Map.of());

        assertThat(decrypt(encrypted, 12, 128)).isEqualTo("S3cret!");
        assertThat(Base64.getDecoder().decode(encrypted)).hasSize(12 + 7 + 16);
    }

    @Test
    @DisplayName("Each call uses a fresh nonce")
    void testFreshNoncePerCall() {
        Object first = evaluator.evaluate("encrypt('usermgmt', 'same')", Map.of());
        Object second = evaluator.evaluate("encrypt('usermgmt', 'same')", Map.of());

        assertThat(first).isNotEqualTo(second);
    }

    @Test
    @DisplayName("Nonce and tag lengths can be set")
    void testCustomLengths() throws Exception {
        ExpressionEvaluator custom = new ExpressionEvaluator(
                EncryptionKeys.of(Map.of("k", EncryptionKeys.key(KEY_BASE64, 16, 96))), new SecretValues());

        String encrypted = (String) custom.evaluate("encrypt('k', 'abc')", Map.of());

        assertThat(decrypt(encrypted, 16, 96)).isEqualTo("abc");
        assertThat(Base64.getDecoder().decode(encrypted)).hasSize(16 + 3 + 12);
    }

    @Test
    @DisplayName("A number or a boolean is encrypted as JavaScript's text for it")
    void testNonStringTextIsStringified() throws Exception {
        assertThat(decrypt((String) evaluator.evaluate("encrypt('usermgmt', 42)", Map.of()), 12, 128)).isEqualTo("42");
        assertThat(decrypt((String) evaluator.evaluate("encrypt('usermgmt', true)", Map.of()), 12, 128)).isEqualTo("true");
    }

    @Test
    @DisplayName("Quotes, backslashes and non-ASCII text survive")
    void testQuoteAndBackslashText() throws Exception {
        String encrypted = (String) evaluator.evaluate("encrypt('usermgmt', pw)", Map.of("pw", "a\"b\\cé"));

        assertThat(decrypt(encrypted, 12, 128)).isEqualTo("a\"b\\cé");
    }

    @Test
    @DisplayName("An unknown key name fails, listing the configured names, never a key")
    void testUnknownKey() {
        assertThatThrownBy(() -> evaluator.evaluate("encrypt('nope', 'x')", Map.of()))
                .isInstanceOf(ExpressionEvaluator.ExpressionException.class)
                .hasMessageContaining("nope")
                .hasMessageContaining("usermgmt")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(KEY_BASE64));
    }

    @Test
    @DisplayName("null, undefined and a wrong number of arguments fail")
    void testNullText() {
        for (String expression : List.of("encrypt('usermgmt', null)", "encrypt('usermgmt', undefined)",
                "encrypt('usermgmt')", "encrypt('usermgmt', 'a', 'b')")) {
            assertThatThrownBy(() -> evaluator.evaluate(expression, Map.of())).as(expression)
                    .isInstanceOf(ExpressionEvaluator.ExpressionException.class)
                    .hasMessageContaining("encrypt");
        }
    }

    @Test
    @DisplayName("The text and the result become secret values of the run")
    void testSecretsCollected() {
        String encrypted = (String) evaluator.evaluate("encrypt('usermgmt', 'Plain-Text-1')", Map.of());

        assertThat(secrets.values()).contains("Plain-Text-1", encrypted);
    }

    @Test
    @DisplayName("Key problems are named by message key")
    void testKeyProblems() {
        assertThat(EncryptionKeys.problem("not base64!", null, null)).contains("engine.expr.encrypt.keyNotBase64");
        assertThat(EncryptionKeys.problem(Base64.getEncoder().encodeToString(new byte[20]), null, null))
                .contains("engine.expr.encrypt.keyLength");
        assertThat(EncryptionKeys.problem(KEY_BASE64, 0, null)).contains("engine.expr.encrypt.nonceLength");
        assertThat(EncryptionKeys.problem(KEY_BASE64, null, 100)).contains("engine.expr.encrypt.tagLength");
        assertThat(EncryptionKeys.problem(null, null, null)).contains("engine.expr.encrypt.keyNotBase64");
        assertThat(EncryptionKeys.problem(KEY_BASE64, 12, 128)).isEmpty();
        assertThat(EncryptionKeys.problem(Base64.getEncoder().encodeToString(new byte[16]), null, null)).isEmpty();
        assertThatThrownBy(() -> EncryptionKeys.key("abc", null, null)).isInstanceOf(IllegalArgumentException.class)
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("abc"));
    }

    @Test
    @DisplayName("encrypt is a reserved name, like the list helpers")
    void testEncryptIsReserved() {
        StepType action = new StepType() {
            public String name() { return "a"; }
            public Set<String> acceptedParams() { return Set.of("x"); }
            public StepOutcome execute(Map<String, Object> params, boolean captureRequested) { return StepOutcome.success("ok"); }
        };
        ScenarioValidator validator = new ScenarioValidator(Map.of("a", action), Set.of("random-user"));
        Scenario scenario = new Scenario("t", null, Map.of("encrypt", new FixtureSpec(null, Map.of("v", 1))),
                List.of(new StepSpec("a", Map.of("x", "1"))));

        assertThatThrownBy(() -> validator.validate(scenario, "e.yaml")).isInstanceOf(ValidationException.class)
                .hasMessageContaining("encrypt");
    }

    @Test
    @DisplayName("The text is a secret value even when encrypt fails on an unknown key (security review)")
    void testTextSecretBeforeKeyLookup() {
        assertThatThrownBy(() -> evaluator.evaluate("encrypt('nope', pw)", Map.of("pw", "Never-Shown-7")))
                .isInstanceOf(ExpressionEvaluator.ExpressionException.class);

        assertThat(secrets.values()).contains("Never-Shown-7");
    }
}
