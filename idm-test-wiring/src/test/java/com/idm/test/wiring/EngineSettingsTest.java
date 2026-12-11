package com.idm.test.wiring;

import com.idm.test.engine.expr.EncryptionKeys;
import com.idm.test.utils.data.PasswordRules;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Password policies and encryption keys from the settings (ITF-78)")
class EngineSettingsTest {

    private static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);

    @Test
    @DisplayName("A named policy is the default rules with its own properties over them")
    void testPasswordPolicies() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("idm.test.password-policies.usermgmt.length", "12")
                .withProperty("idm.test.password-policies.usermgmt.symbol-set", "@#")
                .withProperty("idm.test.password-policies.other.symbols", "0");

        assertThat(EngineSettings.passwordPolicies(env))
                .containsEntry("usermgmt", new PasswordRules(12, 1, 1, 1, 1, "@#"))
                .containsEntry("other", new PasswordRules(16, 1, 1, 1, 0, "!#$%&*@^"));
        assertThat(EngineSettings.passwordPolicies(new MockEnvironment())).isEmpty();
    }

    @Test
    @DisplayName("Valid keys are usable by name; an invalid one is left out")
    void testEncryptionKeys() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("idm.test.encryption.usermgmt.key", KEY)
                .withProperty("idm.test.encryption.usermgmt.nonce-length", "16")
                .withProperty("idm.test.encryption.broken.key", "abc");

        EncryptionKeys keys = EngineSettings.encryptionKeys(env);

        assertThat(keys.names()).containsExactly("usermgmt");
        assertThat(keys.get("usermgmt").orElseThrow().nonceLength()).isEqualTo(16);
        assertThat(keys.get("usermgmt").orElseThrow().tagBits()).isEqualTo(128);
    }
}
