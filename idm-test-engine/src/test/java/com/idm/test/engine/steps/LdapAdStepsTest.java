package com.idm.test.engine.steps;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.idm.test.connector.ldap.client.AdPassword;
import com.idm.test.connector.ldap.client.DirectorySettings;
import com.idm.test.connector.ldap.client.DirectoryType;
import com.idm.test.connector.ldap.client.EdirectoryConnector;
import com.idm.test.connector.ldap.client.LdapDirectories;
import com.idm.test.engine.i18n.Messages;
import com.idm.test.engine.spi.StepContext;
import com.idm.test.engine.spi.StepOutcome;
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

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The ldap.* steps' Active Directory parameters (ITF-33) against an embedded directory with AD's
 * attributes in its schema. The directory claims {@code type: active-directory} and an
 * {@code ldaps://} URL through its settings, which the checks read; the socket is plain LDAP.
 * UnboundID is not AD: these tests prove what the steps send and refuse, not how AD answers.
 */
@DisplayName("ldap.* steps on Active Directory")
class LdapAdStepsTest {

    private static final String BASE_DN = "dc=test,dc=com";
    private static final String BIND_DN = "cn=admin,dc=test,dc=com";
    private static final String BIND_PASSWORD = "test";
    private static final String REFUSED_PASSWORD = "Sekr3t-Value-99";
    private static final List<String> AD_CLASSES = List.of("top", "person", "extensibleObject");

    private static EmbeddedLdapServer server;
    private static LdapDirectories ad;
    private static LdapDirectories adOverLdap;
    private static LdapDirectories plain;
    private static LdapDirectories closed;
    /** A plain-LDAP directory whose binds answer as AD would for the DNs BindAnswers names. */
    private static LdapDirectories logins;
    private static final BindAnswers BINDS = new BindAnswers();

    private ListAppender<ILoggingEvent> logs;

    /** Refuses a write carrying {@link #REFUSED_PASSWORD} as AD's policy does, quoting it as no AD would. */
    static final class PolicyRefusal extends InMemoryOperationInterceptor {
        private static final byte[] REFUSED = AdPassword.encode(REFUSED_PASSWORD);

        @Override
        public void processAddRequest(InMemoryInterceptedAddRequest request) throws LDAPException {
            Attribute password = request.getRequest().getAttribute("unicodePwd");
            if (password != null && Arrays.equals(password.getValueByteArray(), REFUSED)) {
                throw refusal();
            }
        }

        @Override
        public void processModifyRequest(InMemoryInterceptedModifyRequest request) throws LDAPException {
            for (Modification modification : request.getRequest().getModifications()) {
                if ("unicodePwd".equalsIgnoreCase(modification.getAttributeName())
                        && Arrays.equals(modification.getValueByteArrays()[0], REFUSED)) {
                    throw refusal();
                }
            }
        }

        private static LDAPException refusal() {
            return new LDAPException(ResultCode.CONSTRAINT_VIOLATION, "0000052D: Constraint violation - "
                    + "check_password_restrictions: the password '" + REFUSED_PASSWORD + "' is too simple");
        }
    }

    /**
     * Answers simple binds as AD does for entries named {@code cn=ad-<code>…} (data 533, 775, …),
     * and counts the binds for each DN, so a test can say how many login attempts a step made.
     */
    static final class BindAnswers extends InMemoryOperationInterceptor {
        final java.util.concurrent.ConcurrentMap<String, java.util.concurrent.atomic.AtomicInteger> binds =
                new java.util.concurrent.ConcurrentHashMap<>();

        int binds(String cn) {
            java.util.concurrent.atomic.AtomicInteger count = binds.get(("cn=" + cn + "," + BASE_DN).toLowerCase(Locale.ROOT));
            return count == null ? 0 : count.get();
        }

        @Override
        public void processSimpleBindRequest(com.unboundid.ldap.listener.interceptor.InMemoryInterceptedSimpleBindRequest request)
                throws LDAPException {
            String dn = request.getRequest().getBindDN().toLowerCase(Locale.ROOT);
            binds.computeIfAbsent(dn, k -> new java.util.concurrent.atomic.AtomicInteger()).incrementAndGet();
            java.util.regex.Matcher code = java.util.regex.Pattern.compile("^cn=ad-([0-9a-f]{3})").matcher(dn);
            if (code.find()) {
                throw new LDAPException(ResultCode.INVALID_CREDENTIALS, "80090308: LdapErr: DSID-0C0903A9, comment: "
                        + "AcceptSecurityContext error, data " + code.group(1) + ", v1db1");
            }
        }
    }

    @BeforeAll
    static void start() throws Exception {
        Schema schema = Schema.mergeSchemas(Schema.getDefaultStandardSchema(), new Schema(new Entry(
                "dn: cn=schema", "objectClass: top", "objectClass: ldapSubentry", "objectClass: subschema",
                "attributeTypes: ( 1.2.840.113556.1.4.90 NAME 'unicodePwd' SYNTAX 1.3.6.1.4.1.1466.115.121.1.40 )",
                "attributeTypes: ( 1.2.840.113556.1.4.8 NAME 'userAccountControl' SYNTAX 1.3.6.1.4.1.1466.115.121.1.15 )",
                "attributeTypes: ( 1.2.840.113556.1.4.221 NAME 'sAMAccountName' SYNTAX 1.3.6.1.4.1.1466.115.121.1.15 )")));
        server = EmbeddedLdapServer.start(BASE_DN, BIND_DN, BIND_PASSWORD, 0, null, schema, new PolicyRefusal(), BINDS);
        ad = only(connector(server.getUrl(), new DirectorySettings(DirectoryType.ACTIVE_DIRECTORY, "ldaps://dc.example:636", BASE_DN)));
        adOverLdap = only(connector(server.getUrl(), new DirectorySettings(DirectoryType.ACTIVE_DIRECTORY, "ldap://dc.example:389", BASE_DN)));
        plain = only(connector(server.getUrl(), new DirectorySettings(DirectoryType.LDAP, server.getUrl(), BASE_DN)));
        closed = only(connector("ldap://localhost:1", new DirectorySettings(DirectoryType.ACTIVE_DIRECTORY, "ldaps://dc.example:636", BASE_DN)));
        logins = only(connector(server.getUrl(), new DirectorySettings(DirectoryType.LDAP, server.getUrl(), BASE_DN)));
    }

    private static EdirectoryConnector connector(String url, DirectorySettings settings) {
        LdapContextSource source = new LdapContextSource();
        source.setUrl(url);
        source.setBase(BASE_DN);
        source.setUserDn(BIND_DN);
        source.setPassword(BIND_PASSWORD);
        source.afterPropertiesSet();
        return new EdirectoryConnector(new LdapTemplate(source), settings);
    }

    private static LdapDirectories only(EdirectoryConnector connector) {
        return LdapDirectories.ofConnectors(Map.of(LdapDirectories.DEFAULT, connector), null);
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

    private static <T> T noRequests(Supplier<T> step) {
        long before = server.requests();
        T result = step.get();
        assertThat(server.requests() - before).as("requests the directory received").isZero();
        return result;
    }

    private static Map<String, Object> params(Object... keysAndValues) {
        Map<String, Object> params = new HashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            params.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return params;
    }

    private static Map<String, Object> person(String cn) {
        return Map.of("objectClass", AD_CLASSES, "cn", cn, "sn", "X");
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

    private static StepOutcome create(LdapDirectories directories, Object... more) {
        return new LdapCreateStep(directories).execute(params(more), false);
    }

    private static StepOutcome update(LdapDirectories directories, Object... more) {
        return new LdapUpdateStep(directories).execute(params(more), false);
    }

    private static void assertFinal(StepOutcome outcome, String text) {
        assertThat(outcome.success()).isFalse();
        assertThat(outcome.isFinal()).as(outcome.message()).isTrue();
        assertThat(outcome.message()).contains(text);
    }

    @Test
    @DisplayName("password: on a directory without type: active-directory is refused before any I/O")
    void testPasswordOnPlainDirectoryRefused() {
        StepOutcome outcome = noRequests(() -> create(plain, "dn", "cn=p1", "password", "Good-Pass-1", "attributes", person("p1")));
        assertFinal(outcome, "type: active-directory");
        assertThat(outcome.message()).contains("'password'").doesNotContain("Good-Pass-1");
        assertFinal(noRequests(() -> update(plain, "dn", "cn=p1", "enabled", false)), "'enabled'");
    }

    @Test
    @DisplayName("password: over ldap:// is refused before any I/O")
    void testPasswordOverLdapRefused() {
        assertFinal(noRequests(() -> create(adOverLdap, "dn", "cn=p2", "password", "Good-Pass-1", "attributes", person("p2"))), "ldaps://");
        assertFinal(noRequests(() -> update(adOverLdap, "dn", "cn=p2", "password", "Good-Pass-1")), "ldaps://");
    }

    @Test
    @DisplayName("A password that is not text, or is empty, is refused before any I/O")
    void testPasswordNotText() {
        assertFinal(noRequests(() -> create(ad, "dn", "cn=p3", "password", 12345678, "attributes", person("p3"))), "'password'");
        assertFinal(noRequests(() -> update(ad, "dn", "cn=p3", "password", "")), "'password'");
    }

    @Test
    @DisplayName("password: with unicodePwd or userPassword among the attributes is refused")
    void testPasswordWithUnicodePwdAttributeRefused() {
        Map<String, Object> attributes = new HashMap<>(person("p4"));
        attributes.put("unicodePwd", "x");
        assertFinal(noRequests(() -> create(ad, "dn", "cn=p4", "password", "Good-Pass-1", "attributes", attributes)), "unicodePwd");
        assertFinal(noRequests(() -> update(ad, "dn", "cn=p4", "password", "Good-Pass-1",
                "attributes", Map.of("userPassword", "y"))), "userPassword");
    }

    @Test
    @DisplayName("enabled: with userAccountControl among the attributes is refused")
    void testEnabledAndAccountControlRefused() {
        Map<String, Object> attributes = new HashMap<>(person("p5"));
        attributes.put("userAccountControl", "512");
        assertFinal(noRequests(() -> create(ad, "dn", "cn=p5", "password", "Good-Pass-1", "enabled", true,
                "attributes", attributes)), "userAccountControl");
        assertFinal(noRequests(() -> update(ad, "dn", "cn=p5", "enabled", true,
                "attributes", Map.of("userAccountControl", "512"))), "userAccountControl");
        assertFinal(noRequests(() -> update(ad, "dn", "cn=p5", "enabled", "yes")), "'enabled'");
    }

    @Test
    @DisplayName("ldap.create with enabled: true needs a password: AD refuses an enabled account without one")
    void testCreateEnabledTrueWithoutPasswordRefused() {
        assertFinal(noRequests(() -> create(ad, "dn", "cn=p6", "enabled", true, "attributes", person("p6"))), "'password'");
    }

    @Test
    @DisplayName("ldap.create with a password writes it and enables the account")
    void testCreateWithPasswordDefaultsEnabled() throws Exception {
        StepOutcome outcome = create(ad, "dn", "cn=p7", "password", "Good-Pass-7", "attributes", person("p7"));

        assertThat(outcome.success()).as(outcome.message()).isTrue();
        assertThat(entry("p7").getAttributeValue("userAccountControl")).isEqualTo("512");
        assertThat(entry("p7").getAttributeValueBytes("unicodePwd")).isEqualTo(AdPassword.encode("Good-Pass-7"));
        assertThat(String.valueOf(outcome.evidence())).doesNotContain("Good-Pass-7");
    }

    @Test
    @DisplayName("ldap.create with enabled: false writes a disabled account")
    void testCreateEnabledFalseWrites514() throws Exception {
        StepOutcome outcome = create(ad, "dn", "cn=p8", "password", "Good-Pass-8", "enabled", false, "attributes", person("p8"));

        assertThat(outcome.success()).as(outcome.message()).isTrue();
        assertThat(entry("p8").getAttributeValue("userAccountControl")).isEqualTo("514");
    }

    @Test
    @DisplayName("ldap.update with only enabled: is a change, and keeps the other flags")
    void testUpdateEnabledOnlyIsEnough() throws Exception {
        add("p9", "userAccountControl: 66048");

        StepOutcome outcome = update(ad, "dn", "cn=p9", "enabled", false);

        assertThat(outcome.success()).as(outcome.message()).isTrue();
        assertThat(entry("p9").getAttributeValue("userAccountControl")).isEqualTo("66050");
    }

    @Test
    @DisplayName("ldap.update resets the password, alone or with attributes")
    void testUpdateResetsPassword() throws Exception {
        add("p10");

        StepOutcome outcome = update(ad, "dn", "cn=p10", "password", "New-Pass-10", "attributes", Map.of("title", "T"));

        assertThat(outcome.success()).as(outcome.message()).isTrue();
        assertThat(entry("p10").getAttributeValueBytes("unicodePwd")).isEqualTo(AdPassword.encode("New-Pass-10"));
        assertThat(entry("p10").getAttributeValue("title")).isEqualTo("T");
        assertThat(outcome.message()).doesNotContain("New-Pass-10");
    }

    @Test
    @DisplayName("ldap.update with nothing to change is refused before any I/O")
    void testUpdateNothingToChange() {
        assertFinal(noRequests(() -> update(ad, "dn", "cn=p11")), "nothing to change");
        assertFinal(noRequests(() -> update(ad, "dn", "cn=p11", "attributes", Map.of())), "nothing to change");
    }

    @Test
    @DisplayName("A password is in no message, evidence or log line, whichever way the step fails")
    void testPasswordNeverInOutputs() {
        List<StepOutcome> outcomes = List.of(
                create(ad, "dn", "cn=p12", "password", REFUSED_PASSWORD, "attributes", person("p12")),
                update(ad, "dn", "cn=p12", "password", REFUSED_PASSWORD),
                create(adOverLdap, "dn", "cn=p12", "password", REFUSED_PASSWORD, "attributes", person("p12")),
                create(closed, "dn", "cn=p12", "password", REFUSED_PASSWORD, "attributes", person("p12")),
                update(closed, "dn", "cn=p12", "password", REFUSED_PASSWORD));

        for (StepOutcome outcome : outcomes) {
            assertThat(outcome.success()).isFalse();
            assertThat(outcome.message()).doesNotContain(REFUSED_PASSWORD);
            assertThat(Messages.render(outcome.detail(), Locale.ENGLISH)).doesNotContain(REFUSED_PASSWORD);
            assertThat(Messages.render(outcome.detail(), Locale.of("es"))).doesNotContain(REFUSED_PASSWORD);
            assertThat(String.valueOf(outcome.evidence())).doesNotContain(REFUSED_PASSWORD);
        }
        assertThat(outcomes.get(0).message()).contains("refused the password").contains("check_password_restrictions");
        assertThat(logs.list).allSatisfy(event -> assertThat(event.getFormattedMessage()).doesNotContain(REFUSED_PASSWORD));
    }

    // ----- ldap.verify: enabled: and login: -----

    private static StepOutcome verify(LdapDirectories directories, StepContext context, Object... more) {
        return new LdapVerifyStep(directories).execute(params(more), false, context);
    }

    private static StepContext attempts() {
        return new StepContext(java.time.Instant.now());
    }

    private static Map<String, Object> login(String password, Object... more) {
        Map<String, Object> login = new HashMap<>(params(more));
        login.put("password", password);
        return login;
    }

    @Test
    @DisplayName("enabled: checks the disabled flag and shows it as a check")
    void testEnabledCheckPassesAndShowsCheck() throws Exception {
        add("v1", "userAccountControl: 66048");

        StepOutcome outcome = verify(ad, attempts(), "dn", "cn=v1", "enabled", true);

        assertThat(outcome.success()).as(outcome.message()).isTrue();
        assertThat(outcome.checks()).anySatisfy(check -> {
            assertThat(check.name()).isEqualTo("enabled");
            assertThat(check.matched()).isTrue();
        });
    }

    @Test
    @DisplayName("enabled: that doesn't match is a failure wait: retries")
    void testEnabledMismatchIsRetryable() throws Exception {
        add("v2", "userAccountControl: 512");

        StepOutcome outcome = verify(ad, attempts(), "dn", "cn=v2", "enabled", false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.isFinal()).isFalse();
        assertThat(outcome.message()).contains("disabled").contains("enabled");
    }

    @Test
    @DisplayName("enabled: on a directory without type: active-directory is refused before any I/O")
    void testEnabledOnPlainDirectoryRefused() {
        assertFinal(noRequests(() -> verify(plain, attempts(), "dn", "cn=v1", "enabled", true)), "type: active-directory");
        assertFinal(noRequests(() -> verify(ad, attempts(), "dn", "cn=v1", "enabled", "yes")), "'enabled'");
        assertFinal(noRequests(() -> verify(ad, attempts(), "dn", "cn=v1", "enabled", true,
                "expect", Map.of("userAccountControl", "512"))), "userAccountControl");
    }

    @Test
    @DisplayName("login: alone is an assertion: the right password passes")
    void testLoginAloneIsAnAssertion() throws Exception {
        add("v3", "userPassword: Right-Pass-3");

        StepOutcome outcome = verify(logins, attempts(), "dn", "cn=v3", "login", login("Right-Pass-3"));

        assertThat(outcome.success()).as(outcome.message()).isTrue();
        assertThat(outcome.checks()).anySatisfy(check -> assertThat(check.name()).isEqualTo("login"));
    }

    @Test
    @DisplayName("No login is tried until every other check of the step passes")
    void testLoginOnlyAfterOtherChecksPass() throws Exception {
        add("v4", "userPassword: Right-Pass-4");

        StepOutcome outcome = verify(logins, attempts(), "dn", "cn=v4", "expect", Map.of("sn", "Not-Yet"),
                "login", login("Right-Pass-4"));

        assertThat(outcome.success()).isFalse();
        assertThat(BINDS.binds("v4")).isZero();
    }

    @Test
    @DisplayName("At most three wrong-password refusals across a step's retries; the third is final")
    void testWrongPasswordLimitIsThreeAcrossRetries() throws Exception {
        add("v5", "userPassword: Right-Pass-5");
        StepContext context = attempts();

        StepOutcome first = verify(logins, context, "dn", "cn=v5", "login", login("Wrong-Pass-5"));
        StepOutcome second = verify(logins, context, "dn", "cn=v5", "login", login("Wrong-Pass-5"));
        StepOutcome third = verify(logins, context, "dn", "cn=v5", "login", login("Wrong-Pass-5"));

        assertThat(first.isFinal()).isFalse();
        assertThat(second.isFinal()).isFalse();
        assertThat(third.isFinal()).isTrue();
        assertThat(third.message()).contains("3");
        assertThat(BINDS.binds("v5")).isEqualTo(3);
        assertThat(first.message() + second.message() + third.message()).doesNotContain("Wrong-Pass-5");
    }

    @Test
    @DisplayName("A disabled account doesn't count toward the limit, so wait: keeps polling")
    void testDisabledDoesNotCount() throws Exception {
        add("ad-533-v6", "userPassword: Right-Pass-6");
        StepContext context = attempts();

        for (int i = 0; i < 5; i++) {
            StepOutcome outcome = verify(logins, context, "dn", "cn=ad-533-v6", "login", login("Right-Pass-6"));
            assertThat(outcome.success()).isFalse();
            assertThat(outcome.isFinal()).as("attempt " + (i + 1)).isFalse();
            assertThat(outcome.message()).contains("disabled");
        }
    }

    @Test
    @DisplayName("accepted: false passes when the password is refused")
    void testAcceptedFalsePassesOnWrongPassword() throws Exception {
        add("v7", "userPassword: New-Pass-7");

        StepOutcome outcome = verify(logins, attempts(), "dn", "cn=v7", "login", login("Old-Pass-7", "accepted", false));

        assertThat(outcome.success()).as(outcome.message()).isTrue();
    }

    @Test
    @DisplayName("accepted: false fails, and wait: retries, while the password still logs in")
    void testAcceptedFalseFailsWhenAccepted() throws Exception {
        add("v8", "userPassword: Old-Pass-8");

        StepOutcome outcome = verify(logins, attempts(), "dn", "cn=v8", "login", login("Old-Pass-8", "accepted", false));

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.isFinal()).isFalse();
    }

    @Test
    @DisplayName("Must change at next logon counts as accepted, and the message says so")
    void testMustChangeCountsAsAccepted() throws Exception {
        add("ad-773-v9", "userPassword: Right-Pass-9");

        StepOutcome outcome = verify(logins, attempts(), "dn", "cn=ad-773-v9", "login", login("Right-Pass-9"));

        assertThat(outcome.success()).as(outcome.message()).isTrue();
        assertThat(outcome.message()).contains("must change");
    }

    @Test
    @DisplayName("A locked-out account fails at once")
    void testLockedIsFinal() throws Exception {
        add("ad-775-v10", "userPassword: Right-Pass-10");

        StepOutcome outcome = verify(logins, attempts(), "dn", "cn=ad-775-v10", "login", login("Right-Pass-10"));

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.isFinal()).isTrue();
        assertThat(outcome.message()).contains("locked out");
    }

    @Test
    @DisplayName("login: on AD over ldap:// is refused before any I/O; malformed login: too")
    void testLoginOverLdapOnAdRefused() {
        assertFinal(noRequests(() -> verify(adOverLdap, attempts(), "dn", "cn=v1", "login", login("Right-Pass-1"))), "ldaps://");
        assertFinal(noRequests(() -> verify(logins, attempts(), "dn", "cn=v1", "login", "Right-Pass-1")), "'login'");
        assertFinal(noRequests(() -> verify(logins, attempts(), "dn", "cn=v1", "login", Map.of("accepted", true))), "'password'");
        assertFinal(noRequests(() -> verify(logins, attempts(), "dn", "cn=v1", "login", login("Right-Pass-1", "accepted", "no"))),
                "'login.accepted'");
    }

    @Test
    @DisplayName("A login check's evidence and checks hold no password")
    void testLoginEvidenceHasNoPassword() throws Exception {
        add("v11", "userPassword: Right-Pass-11");

        StepOutcome right = verify(logins, attempts(), "dn", "cn=v11", "login", login("Right-Pass-11"));
        StepOutcome wrong = verify(logins, attempts(), "dn", "cn=v11", "login", login("Wrong-Pass-11"));

        for (StepOutcome outcome : List.of(right, wrong)) {
            assertThat(String.valueOf(outcome.evidence())).doesNotContain("Right-Pass-11").doesNotContain("Wrong-Pass-11");
            assertThat(String.valueOf(outcome.checks())).doesNotContain("Right-Pass-11").doesNotContain("Wrong-Pass-11");
            assertThat(outcome.message()).doesNotContain("Right-Pass-11").doesNotContain("Wrong-Pass-11");
        }
    }

    @Test
    @DisplayName("unicodePwd can't be verified, like userPassword")
    void testUnicodePwdNotVerifiable() {
        assertFinal(noRequests(() -> verify(ad, attempts(), "dn", "cn=v1", "expect", Map.of("unicodePwd", "x"))), "cannot");
    }

    @Test
    @DisplayName("ldap.verify with nothing to check is refused; exists: stands alone")
    void testNothingToCheck() {
        assertFinal(noRequests(() -> verify(ad, attempts(), "dn", "cn=v1")), "checks nothing");
        assertFinal(noRequests(() -> verify(ad, attempts(), "dn", "cn=v1", "exists", true, "enabled", true)), "'exists'");
    }

    @Test
    @DisplayName("ldap.create with password: keeps a userAccountControl the scenario wrote (ITF-33 review)")
    void testCreateKeepsScenarioAccountControl() throws Exception {
        Map<String, Object> attributes = new HashMap<>(person("p13"));
        attributes.put("userAccountControl", "66048");

        StepOutcome outcome = create(ad, "dn", "cn=p13", "password", "Good-Pass-13", "attributes", attributes);

        assertThat(outcome.success()).as(outcome.message()).isTrue();
        assertThat(entry("p13").getAttributeValue("userAccountControl")).isEqualTo("66048");
    }
}
