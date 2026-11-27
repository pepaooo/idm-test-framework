package com.idm.test.connector.ldap.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.OptionalInt;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("userAccountControl bits")
class AccountControlTest {

    @Test
    @DisplayName("Enabling or disabling changes only the disabled bit")
    void testWithEnabled() {
        assertThat(AccountControl.withEnabled(66048, false)).isEqualTo(66050);
        assertThat(AccountControl.withEnabled(66050, true)).isEqualTo(66048);
        assertThat(AccountControl.withEnabled(512, true)).isEqualTo(512);
        assertThat(AccountControl.withEnabled(514, false)).isEqualTo(514);
        assertThat(AccountControl.NORMAL).isEqualTo(512);
        assertThat(AccountControl.DISABLED_BIT).isEqualTo(2);
    }

    @Test
    @DisplayName("enabled reads the disabled bit")
    void testEnabled() {
        assertThat(AccountControl.enabled(514)).isFalse();
        assertThat(AccountControl.enabled(512)).isTrue();
        assertThat(AccountControl.enabled(66048)).isTrue();
    }

    @Test
    @DisplayName("parse reads one number, and nothing else")
    void testParse() {
        assertThat(AccountControl.parse("512")).isEqualTo(OptionalInt.of(512));
        assertThat(AccountControl.parse(514)).isEqualTo(OptionalInt.of(514));
        assertThat(AccountControl.parse(" 66048 ")).isEqualTo(OptionalInt.of(66048));
        assertThat(AccountControl.parse("x")).isEmpty();
        assertThat(AccountControl.parse(List.of("1", "2"))).isEmpty();
        assertThat(AccountControl.parse(null)).isEmpty();
    }
}
