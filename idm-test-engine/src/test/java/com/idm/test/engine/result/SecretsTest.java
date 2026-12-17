package com.idm.test.engine.result;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Which keys hold a secret value")
class SecretsTest {

    @Test
    @DisplayName("A key holds a secret value when it ends with a secret word, not when it merely contains one (ITF-104)")
    void testHoldsSecretValueByEnding() {
        assertThat(List.of("token", "accessToken", "access_token", "apiToken", "userPassword", "clientSecret",
                "Authorization", "X-Api-Key", "Set-Cookie", "credentials", "PASSWORD"))
                .allMatch(Secrets::holdsSecretValue);
        assertThat(List.of("passwordRequired", "pwdChangedTime", "passwordPolicy", "tokenType", "token_type",
                "note", "newValue")).noneMatch(Secrets::holdsSecretValue);
        assertThat(Secrets.holdsSecretValue(null)).isFalse();
    }
}
