package com.idm.test.connector.ldap.client;

import com.idm.test.core.model.OperationResult;
import com.idm.test.utils.ldap.EmbeddedLdapServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.naming.AuthenticationException;
import javax.naming.CommunicationException;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Login checks")
class LoginCheckTest {

    private static final String BASE_DN = "dc=test,dc=com";
    private static EmbeddedLdapServer server;

    @BeforeAll
    static void start() throws Exception {
        server = EmbeddedLdapServer.start(BASE_DN, "cn=admin,dc=test,dc=com", "test", 0, null);
        server.getServer().add("dn: cn=login.user," + BASE_DN, "objectClass: top", "objectClass: person",
                "cn: login.user", "sn: X", "userPassword: Right-Pass-1");
    }

    @AfterAll
    static void stop() {
        server.close();
    }

    /** What AD (and Samba) put in a refused bind's message, as read from the Samba check of 2026-11-27. */
    private static AuthenticationException ad(String code) {
        return new AuthenticationException("[LDAP: error code 49 - 80090308: LdapErr: DSID-0C0903A9, comment: "
                + "AcceptSecurityContext error, data " + code + ", v1db1]");
    }

    @Test
    @DisplayName("AD's reason codes are read from the refused bind")
    void testClassifiesAdCodes() {
        DirectoryType ad = DirectoryType.ACTIVE_DIRECTORY;
        assertThat(LoginCheck.classify(ad, ad("52e"))).isEqualTo(LoginOutcome.WRONG_PASSWORD);
        assertThat(LoginCheck.classify(ad, ad("533"))).isEqualTo(LoginOutcome.DISABLED);
        assertThat(LoginCheck.classify(ad, ad("775"))).isEqualTo(LoginOutcome.LOCKED);
        assertThat(LoginCheck.classify(ad, ad("773"))).isEqualTo(LoginOutcome.ACCEPTED_MUST_CHANGE);
        assertThat(LoginCheck.classify(ad, ad("532"))).isEqualTo(LoginOutcome.ACCEPTED_EXPIRED);
        assertThat(LoginCheck.classify(ad, ad("701"))).isEqualTo(LoginOutcome.ACCOUNT_EXPIRED);
        assertThat(LoginCheck.classify(ad, ad("525"))).isEqualTo(LoginOutcome.OTHER);
        assertThat(LoginCheck.classify(ad, new CommunicationException("refused"))).isEqualTo(LoginOutcome.OTHER);
    }

    @Test
    @DisplayName("On a plain directory, any refused credentials are a wrong password")
    void testClassifiesPlainLdap() {
        assertThat(LoginCheck.classify(DirectoryType.LDAP, new AuthenticationException("[LDAP: error code 49 - Invalid Credentials]")))
                .isEqualTo(LoginOutcome.WRONG_PASSWORD);
        assertThat(LoginCheck.classify(DirectoryType.LDAP, new CommunicationException("refused"))).isEqualTo(LoginOutcome.OTHER);
        // An AD configured without type: still says why it refused, and that is read.
        assertThat(LoginCheck.classify(DirectoryType.LDAP, ad("533"))).isEqualTo(LoginOutcome.DISABLED);
    }

    @Test
    @DisplayName("Which outcomes mean the password was right, and which count toward lockout")
    void testOutcomeMeanings() {
        assertThat(LoginOutcome.WRONG_PASSWORD.countsTowardLockout()).isTrue();
        for (LoginOutcome outcome : LoginOutcome.values()) {
            if (outcome != LoginOutcome.WRONG_PASSWORD) {
                assertThat(outcome.countsTowardLockout()).as(outcome.name()).isFalse();
            }
        }
        assertThat(LoginOutcome.ACCEPTED.passwordRight()).isTrue();
        assertThat(LoginOutcome.ACCEPTED_MUST_CHANGE.passwordRight()).isTrue();
        assertThat(LoginOutcome.ACCEPTED_EXPIRED.passwordRight()).isTrue();
        assertThat(LoginOutcome.DISABLED.passwordRight()).isTrue();
        assertThat(LoginOutcome.ACCOUNT_EXPIRED.passwordRight()).isTrue();
        assertThat(LoginOutcome.WRONG_PASSWORD.passwordRight()).isFalse();
        assertThat(LoginOutcome.LOCKED.passwordRight()).isFalse();
        assertThat(LoginOutcome.OTHER.passwordRight()).isFalse();
    }

    @Test
    @DisplayName("The login DN keeps its escapes when the base is added")
    void testLoginDnKeepsEscapes() {
        assertThat(LoginCheck.fullDn("CN=Doe\\, John,OU=Joiners", "DC=corp,DC=example"))
                .isEqualTo("CN=Doe\\, John,OU=Joiners,DC=corp,DC=example");
        assertThat(LoginCheck.fullDn("cn=a", "")).isEqualTo("cn=a");
        assertThat(LoginCheck.fullDn("cn=a", null)).isEqualTo("cn=a");
    }

    @Test
    @DisplayName("login binds as the entry: the right password is accepted, a wrong one refused")
    void testLoginAgainstDirectory() {
        EdirectoryConnector connector = new EdirectoryConnector(null,
                new DirectorySettings(DirectoryType.LDAP, server.getUrl(), BASE_DN));

        OperationResult<LoginOutcome> right = connector.login("cn=login.user", "Right-Pass-1");
        OperationResult<LoginOutcome> wrong = connector.login("cn=login.user", "Wrong-Pass-1");

        assertThat(right.getData()).hasValue(LoginOutcome.ACCEPTED);
        assertThat(wrong.getData()).hasValue(LoginOutcome.WRONG_PASSWORD);
        assertThat(wrong.getMessage()).doesNotContain("Wrong-Pass-1");
    }

    @Test
    @DisplayName("A directory that can't be reached is OTHER, with no password in the message")
    void testLoginUnreachable() {
        EdirectoryConnector connector = new EdirectoryConnector(null,
                new DirectorySettings(DirectoryType.ACTIVE_DIRECTORY, "ldap://localhost:1", BASE_DN));

        OperationResult<LoginOutcome> result = connector.login("cn=login.user", "Unreach-Pass-1");

        assertThat(result.getData()).hasValue(LoginOutcome.OTHER);
        assertThat(result.getMessage()).doesNotContain("Unreach-Pass-1");
    }
}
