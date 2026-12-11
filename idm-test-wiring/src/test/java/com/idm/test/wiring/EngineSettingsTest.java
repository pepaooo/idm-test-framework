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

    @Test
    @DisplayName("Login passwords and every token a login obtains join the run's secret values (ITF-78 review)")
    void testLoginSecretsRegistered() throws Exception {
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/auth-server/login", exchange -> {
            exchange.getResponseHeaders().add("Authorization", "Bearer tok-abc-123");
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            com.idm.test.connector.rest.config.RestProperties rest = new com.idm.test.connector.rest.config.RestProperties();
            com.idm.test.connector.rest.config.RestProperties.RestApiConfig config =
                    new com.idm.test.connector.rest.config.RestProperties.RestApiConfig();
            config.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            com.idm.test.connector.rest.config.RestProperties.LoginConfig login =
                    new com.idm.test.connector.rest.config.RestProperties.LoginConfig();
            login.setPath("/auth-server/login");
            login.setUsername("svc");
            login.setPassword("login-pass-55");
            config.setLogin(login);
            rest.getRest().put("usermgmt", config);
            com.idm.test.connector.rest.client.RestAuthenticator authenticator =
                    com.idm.test.connector.rest.client.RestAuthenticator.withoutOAuth();
            com.idm.test.engine.result.SecretValues values = new com.idm.test.engine.result.SecretValues();

            EngineSettings.maskLogins(authenticator, rest, values);
            assertThat(values.values()).contains("login-pass-55");
            authenticator.authorize("usermgmt", config);

            assertThat(values.values()).contains("tok-abc-123", "Bearer tok-abc-123");
        } finally {
            server.stop(0);
        }
    }
}
