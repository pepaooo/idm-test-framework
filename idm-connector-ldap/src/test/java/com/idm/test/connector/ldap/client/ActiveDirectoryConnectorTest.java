package com.idm.test.connector.ldap.client;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.idm.test.connector.ldap.model.LdapUser;
import com.idm.test.core.model.OperationResult;
import com.idm.test.utils.ldap.EmbeddedLdapServer;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedAddRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedModifyRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryOperationInterceptor;
import com.unboundid.ldap.sdk.Attribute;
import com.unboundid.ldap.sdk.Entry;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.Modification;
import com.unboundid.ldap.sdk.ResultCode;
import com.unboundid.ldap.sdk.schema.Schema;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.ldap.core.LdapTemplate;
import org.springframework.ldap.core.support.LdapContextSource;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The connector's Active Directory parts against an embedded directory with AD's attributes added
 * to its schema. UnboundID is not AD: these tests prove what the connector sends and how it words
 * a refusal, not how AD answers (the Samba container test does that).
 */
@DisplayName("Active Directory accounts in the connector")
class ActiveDirectoryConnectorTest {

    static final String BASE_DN = "dc=test,dc=com";
    private static final String BIND_DN = "cn=admin,dc=test,dc=com";
    private static final String BIND_PASSWORD = "test";
    /** A password this directory refuses the way AD's policy does, quoting it, as no real AD would. */
    static final String REFUSED_PASSWORD = "Sekr3t-Value-99";

    /** userAccountControl takes any text here, so the tests can store values AD never would. */
    static final Schema AD_SCHEMA;

    static {
        try {
            AD_SCHEMA = Schema.mergeSchemas(Schema.getDefaultStandardSchema(), new Schema(new Entry(
                    "dn: cn=schema", "objectClass: top", "objectClass: ldapSubentry", "objectClass: subschema",
                    "attributeTypes: ( 1.2.840.113556.1.4.90 NAME 'unicodePwd' SYNTAX 1.3.6.1.4.1.1466.115.121.1.40 )",
                    "attributeTypes: ( 1.2.840.113556.1.4.8 NAME 'userAccountControl' SYNTAX 1.3.6.1.4.1.1466.115.121.1.15 )",
                    "attributeTypes: ( 1.2.840.113556.1.4.221 NAME 'sAMAccountName' SYNTAX 1.3.6.1.4.1.1466.115.121.1.15 )",
                    "attributeTypes: ( 1.3.6.1.4.1.32473.1.2 NAME 'secretAnswer' SYNTAX 1.3.6.1.4.1.1466.115.121.1.15 )")));
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** Refuses any add or modify that carries {@link #REFUSED_PASSWORD}, as AD's policy would. */
    static final class PolicyRefusal extends InMemoryOperationInterceptor {
        private static final byte[] REFUSED = AdPassword.encode(REFUSED_PASSWORD);

        @Override
        public void processAddRequest(InMemoryInterceptedAddRequest request) throws LDAPException {
            Attribute password = request.getRequest().getAttribute("unicodePwd");
            if (password != null && java.util.Arrays.equals(password.getValueByteArray(), REFUSED)) {
                throw refusal();
            }
        }

        @Override
        public void processModifyRequest(InMemoryInterceptedModifyRequest request) throws LDAPException {
            for (Modification modification : request.getRequest().getModifications()) {
                if ("secretAnswer".equalsIgnoreCase(modification.getAttributeName())) {
                    throw new LDAPException(ResultCode.UNWILLING_TO_PERFORM,
                            "cannot store '" + modification.getValues()[0] + "'");
                }
                if ("unicodePwd".equalsIgnoreCase(modification.getAttributeName())
                        && java.util.Arrays.equals(modification.getValueByteArrays()[0], REFUSED)) {
                    throw refusal();
                }
            }
        }

        private static LDAPException refusal() {
            return new LDAPException(ResultCode.CONSTRAINT_VIOLATION, "0000052D: Constraint violation - "
                    + "check_password_restrictions: the password '" + REFUSED_PASSWORD + "' is too simple");
        }
    }

    private static EmbeddedLdapServer server;
    private static EdirectoryConnector connector;

    private ListAppender<ILoggingEvent> logs;

    @BeforeAll
    static void start() throws Exception {
        server = EmbeddedLdapServer.start(BASE_DN, BIND_DN, BIND_PASSWORD, 0, null, AD_SCHEMA, new PolicyRefusal());
        connector = connectorTo(server, new DirectorySettings(DirectoryType.ACTIVE_DIRECTORY, "ldaps://dc.example:636", BASE_DN));
    }

    /** A connector to {@code server}, claiming {@code settings} (which the checks read, not the socket). */
    static EdirectoryConnector connectorTo(EmbeddedLdapServer server, DirectorySettings settings) {
        LdapContextSource source = new LdapContextSource();
        source.setUrl(server.getUrl());
        source.setBase(BASE_DN);
        source.setUserDn(BIND_DN);
        source.setPassword(BIND_PASSWORD);
        source.afterPropertiesSet();
        return new EdirectoryConnector(new LdapTemplate(source), settings);
    }

    @AfterAll
    static void stop() {
        server.close();
    }

    @BeforeEach
    void captureLogs() {
        logs = new ListAppender<>();
        logs.start();
        ((Logger) LoggerFactory.getLogger(EdirectoryConnector.class)).addAppender(logs);
    }

    @AfterEach
    void releaseLogs() {
        ((Logger) LoggerFactory.getLogger(EdirectoryConnector.class)).detachAppender(logs);
    }

    private static LdapUser user(String cn) {
        LdapUser user = new LdapUser();
        user.setDn("cn=" + cn);
        user.setCn(cn);
        user.setSn("X");
        user.addCustomAttribute("objectClass", List.of("top", "person", "extensibleObject"));
        return user;
    }

    private static Entry entry(String cn) throws LDAPException {
        return server.getServer().getEntry("cn=" + cn + "," + BASE_DN);
    }

    private static void add(String cn, String... lines) throws Exception {
        List<String> ldif = new java.util.ArrayList<>(List.of("dn: cn=" + cn + "," + BASE_DN, "objectClass: top",
                "objectClass: person", "objectClass: extensibleObject", "cn: " + cn, "sn: X"));
        ldif.addAll(List.of(lines));
        server.getServer().add(ldif.toArray(String[]::new));
    }

    private void assertNowhere(String secret, OperationResult<?> result) {
        assertThat(result.getMessage()).doesNotContain(secret);
        result.getThrowable().ifPresent(e -> {
            assertThat(String.valueOf(e.getMessage())).doesNotContain(secret);
            assertThat(EdirectoryConnector.createProblem(e).english()).doesNotContain(secret);
            assertThat(EdirectoryConnector.updateProblem(Map.of(), e).english()).doesNotContain(secret);
        });
        assertThat(logs.list).allSatisfy(event -> assertThat(event.getFormattedMessage()).doesNotContain(secret));
    }

    @Test
    @DisplayName("create sends unicodePwd as the quoted UTF-16LE bytes, and the account control given")
    void testCreateSendsUnicodePwdBytes() throws Exception {
        OperationResult<LdapUser> result = connector.create(user("ad.create"), "Pä\"ss€1x", AccountControl.NORMAL);

        assertThat(result.isSuccess()).as(result.getMessage()).isTrue();
        assertThat(entry("ad.create").getAttributeValueBytes("unicodePwd"))
                .isEqualTo("\"Pä\"ss€1x\"".getBytes(StandardCharsets.UTF_16LE));
        assertThat(entry("ad.create").getAttributeValue("userAccountControl")).isEqualTo("512");
        assertNowhere("Pä\"ss€1x", result);
    }

    @Test
    @DisplayName("update replaces unicodePwd in the same request as the other attributes")
    void testUpdateReplacesPassword() throws Exception {
        add("ad.reset", "unicodePwd:: " + java.util.Base64.getEncoder().encodeToString(AdPassword.encode("Old-Pass-1")));

        OperationResult<Void> result = connector.update("cn=ad.reset", Map.of("title", "Reset"), "New-Pass-2");

        assertThat(result.isSuccess()).as(result.getMessage()).isTrue();
        assertThat(entry("ad.reset").getAttributeValueBytes("unicodePwd")).isEqualTo(AdPassword.encode("New-Pass-2"));
        assertThat(entry("ad.reset").getAttributeValue("title")).isEqualTo("Reset");
    }

    @Test
    @DisplayName("Disabling and enabling change only the disabled flag")
    void testSetEnabledKeepsOtherFlags() throws Exception {
        add("ad.flags", "userAccountControl: 66048");

        assertThat(connector.setEnabled("cn=ad.flags", false).isSuccess()).isTrue();
        assertThat(entry("ad.flags").getAttributeValue("userAccountControl")).isEqualTo("66050");
        assertThat(connector.setEnabled("cn=ad.flags", true).isSuccess()).isTrue();
        assertThat(entry("ad.flags").getAttributeValue("userAccountControl")).isEqualTo("66048");
    }

    @Test
    @DisplayName("An unreadable userAccountControl fails, names the attribute, and is left alone")
    void testEnabledWithUnreadableAccountControl() throws Exception {
        add("ad.none");
        add("ad.text", "userAccountControl: abc");
        add("ad.two", "userAccountControl: 512", "userAccountControl: 514");

        for (String cn : List.of("ad.none", "ad.text", "ad.two")) {
            List<String> before = entry(cn).hasAttribute("userAccountControl")
                    ? List.of(entry(cn).getAttributeValues("userAccountControl")) : List.of();
            OperationResult<Void> result = connector.setEnabled("cn=" + cn, false);

            assertThat(result.isSuccess()).as(cn).isFalse();
            assertThat(result.getMessage()).as(cn).contains("userAccountControl").contains("cn=" + cn);
            List<String> after = entry(cn).hasAttribute("userAccountControl")
                    ? List.of(entry(cn).getAttributeValues("userAccountControl")) : List.of();
            assertThat(after).as(cn).isEqualTo(before);
        }
    }

    @Test
    @DisplayName("readAttributes never returns unicodePwd")
    void testReadAttributesNeverReturnsUnicodePwd() throws Exception {
        add("ad.read", "unicodePwd:: " + java.util.Base64.getEncoder().encodeToString(AdPassword.encode("Hidden-1")));

        Map<String, Object> attributes = connector.readAttributes("cn=ad.read").getData().orElseThrow();

        assertThat(attributes).containsKey("cn").doesNotContainKey("unicodePwd");
    }

    @Test
    @DisplayName("A password the policy refuses gives AD's reason, and the password appears nowhere")
    void testPolicyRefusalGivesReasonNotPassword() {
        OperationResult<LdapUser> created = connector.create(user("ad.weak"), REFUSED_PASSWORD, AccountControl.NORMAL);

        assertThat(created.isSuccess()).isFalse();
        LdapProblem problem = EdirectoryConnector.createProblem(created.getThrowable().orElseThrow());
        assertThat(problem.kind()).isEqualTo(LdapProblem.Kind.PASSWORD_REFUSED);
        assertThat(problem.english()).contains("check_password_restrictions").contains("****");
        assertThat(created.getMessage()).isEqualTo(problem.english());
        assertNowhere(REFUSED_PASSWORD, created);

        OperationResult<Void> updated = connector.update("cn=ad.weak", Map.of(), REFUSED_PASSWORD);
        assertThat(updated.isSuccess()).isFalse();
        assertNowhere(REFUSED_PASSWORD, updated);
    }

    @Test
    @DisplayName("A dropped connection during a password write never shows the password")
    void testDroppedConnectionHidesPassword() {
        LdapContextSource source = new LdapContextSource();
        source.setUrl("ldap://localhost:1");
        source.setBase(BASE_DN);
        source.afterPropertiesSet();
        EdirectoryConnector closed = new EdirectoryConnector(new LdapTemplate(source),
                new DirectorySettings(DirectoryType.ACTIVE_DIRECTORY, "ldaps://dc.example:636", BASE_DN));

        assertNowhere("Dropped-Pass-3", closed.create(user("ad.dropped"), "Dropped-Pass-3", AccountControl.NORMAL));
        assertNowhere("Dropped-Pass-3", closed.update("cn=ad.dropped", Map.of(), "Dropped-Pass-3"));
    }

    @Test
    @DisplayName("A reset sent with a secret-named attribute never passes that attribute's value on")
    void testResetWithSecretAttributeHidesItsValue() throws Exception {
        add("ad.secret");

        OperationResult<Void> result = connector.update("cn=ad.secret", Map.of("secretAnswer", "Answer-Value-42"), "Good-Pass-5");

        assertThat(result.isSuccess()).isFalse();
        assertNowhere("Answer-Value-42", result);
        assertNowhere("Good-Pass-5", result);
    }
}
