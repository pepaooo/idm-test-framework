package com.idm.test.connector.ldap.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("AD password encoding")
class AdPasswordTest {

    @Test
    @DisplayName("unicodePwd is the password in double quotes, UTF-16LE")
    void testEncodesQuotedUtf16le() {
        assertThat(AdPassword.encode("Ab1!")).isEqualTo("\"Ab1!\"".getBytes(StandardCharsets.UTF_16LE));
        assertThat(AdPassword.encode("Ab1!")).hasSize(12);
    }

    @Test
    @DisplayName("Quotes, accents and symbols outside Latin-1 are encoded as they are, with no escaping")
    void testEncodesQuotesAndNonLatin() {
        byte[] encoded = AdPassword.encode("Pä\"ss€1x");
        assertThat(encoded).isEqualTo("\"Pä\"ss€1x\"".getBytes(StandardCharsets.UTF_16LE));
        assertThat(new String(encoded, StandardCharsets.UTF_16LE)).isEqualTo("\"Pä\"ss€1x\"");
    }

    @Test
    @DisplayName("AD's policy refusal gives its reason, never the password")
    void testRefusalReason() {
        String message = "[LDAP: error code 19 - 0000052D: Constraint violation - check_password_restrictions: "
                + "the password is too short. It should be equal to or longer than 7 characters!]";
        assertThat(AdPassword.refusalReason(message, "abc")).hasValue(
                "Constraint violation - check_password_restrictions: the password is too short. "
                        + "It should be equal to or longer than 7 characters!");
        assertThat(AdPassword.refusalReason("[LDAP: error code 19 - 0000052D: password 'Sekr3t-Value-99' refused]",
                "Sekr3t-Value-99")).hasValue("password '****' refused");
        assertThat(AdPassword.refusalReason("[LDAP: error code 32 - No Such Object]", "abc")).isEmpty();
        assertThat(AdPassword.scrub("x Sekr3t-Value-99 y", "Sekr3t-Value-99")).isEqualTo("x **** y");
    }

    @Test
    @DisplayName("A password containing ] is masked whole, not cut where AD's message ends")
    void testRefusalReasonWithBracketInPassword() {
        String password = "Ab]cd-Secret-9";
        String message = "[LDAP: error code 19 - 0000052D: password '" + password + "' refused]";
        assertThat(AdPassword.refusalReason(message, password).orElseThrow())
                .doesNotContain("Ab").doesNotContain("cd-Secret-9").contains("****");
    }
}
