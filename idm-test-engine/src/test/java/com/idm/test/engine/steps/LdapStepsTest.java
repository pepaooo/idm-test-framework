package com.idm.test.engine.steps;

import com.idm.test.connector.ldap.client.EdirectoryConnector;
import com.idm.test.connector.ldap.client.LdapDirectories;
import com.idm.test.engine.spi.Check;
import com.idm.test.engine.spi.FailureKind;
import com.idm.test.engine.spi.LdapEvidence;
import com.idm.test.engine.i18n.Messages;
import com.idm.test.engine.spi.StepOutcome;
import com.idm.test.engine.spi.StepType;
import com.idm.test.utils.ldap.EmbeddedLdapServer;
import com.unboundid.ldap.sdk.Entry;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.ResultCode;
import com.unboundid.ldap.sdk.schema.Schema;
import com.unboundid.ldif.LDIFException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ldap.core.LdapTemplate;
import org.springframework.ldap.core.support.LdapContextSource;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Drives the LDAP step types against an embedded directory.
 * <p>
 * Builds the LdapTemplate directly rather than through Spring, because this module has no
 * Spring context by design. Nothing here mocks the connector (ITF-66): a step that must not touch
 * the directory is checked with the server's request count, a directory that fails is one on a
 * closed port, and a second embedded server stands in for a second directory.
 */
@DisplayName("LDAP step types")
class LdapStepsTest {

    private static final String BASE_DN = "dc=test,dc=com";
    private static final String BIND_DN = "cn=admin,dc=test,dc=com";
    private static final String BIND_PASSWORD = "test";

    /** A secret-looking attribute the standard schema lacks, for the masking tests. */
    private static final String SECRET_ATTRIBUTE =
            "( 1.3.6.1.4.1.32473.1.1 NAME 'secretAnswer' SYNTAX 1.3.6.1.4.1.1466.115.121.1.15 )";
    /** Nothing listens here: a directory that always fails to connect. */
    private static final String CLOSED_PORT = "ldap://localhost:1";

    private static EmbeddedLdapServer server;
    /** A second directory, for the tests that choose between two. */
    private static EmbeddedLdapServer other;
    private static EdirectoryConnector connector;
    private static LdapDirectories directories;

    @BeforeAll
    static void startDirectory() throws Exception {
        Schema schema = Schema.mergeSchemas(Schema.getDefaultStandardSchema(), new Schema(new Entry(
                "dn: cn=schema", "objectClass: top", "objectClass: ldapSubentry", "objectClass: subschema",
                "attributeTypes: " + SECRET_ATTRIBUTE)));
        server = EmbeddedLdapServer.start(
                BASE_DN, BIND_DN, BIND_PASSWORD, 0, "scenarios/engine-test.ldif", schema);
        other = EmbeddedLdapServer.start(
                BASE_DN, BIND_DN, BIND_PASSWORD, 0, "scenarios/engine-test.ldif");

        connector = connectorAt(server.getUrl(), BIND_PASSWORD);
        directories = only(connector);
    }

    private static EdirectoryConnector connectorAt(String url, String password) {
        LdapContextSource contextSource = new LdapContextSource();
        contextSource.setUrl(url);
        contextSource.setBase(BASE_DN);
        contextSource.setUserDn(BIND_DN);
        contextSource.setPassword(password);
        contextSource.afterPropertiesSet();
        return new EdirectoryConnector(new LdapTemplate(contextSource));
    }

    /** Directories "a" (the class's server) and "b" (the second one), with the given default. */
    private static LdapDirectories two(String defaultName) {
        return LdapDirectories.ofConnectors(
                Map.of("a", connector, "b", connectorAt(other.getUrl(), BIND_PASSWORD)), defaultName);
    }

    /** Runs {@code step} and asserts {@code directory} received nothing, not even a bind. */
    private static <T> T noRequests(EmbeddedLdapServer directory, Supplier<T> step) {
        long before = directory.requests();
        T result = step.get();
        assertThat(directory.requests() - before).as("requests the directory received").isZero();
        return result;
    }

    /** Adds a person entry at {@code dn} (relative to the base) with the given extra LDIF lines. */
    private static String addPerson(EmbeddedLdapServer directory, String dn, String... lines) {
        List<String> ldif = new java.util.ArrayList<>(List.of("dn: " + dn + "," + BASE_DN, "objectClass: top",
                "objectClass: person", "objectClass: organizationalPerson", "objectClass: inetOrgPerson",
                "cn: " + dn.substring(3, dn.indexOf(',')), "sn: X"));
        ldif.addAll(List.of(lines));
        try {
            directory.getServer().add(ldif.toArray(String[]::new));
        } catch (LDAPException | LDIFException e) {
            throw new IllegalStateException(e);
        }
        return dn;
    }

    /** Removes the entry at {@code dn} if it is there. */
    private static void remove(EmbeddedLdapServer directory, String dn) {
        try {
            directory.getServer().delete(dn + "," + BASE_DN);
        } catch (LDAPException e) {
            if (e.getResultCode() != ResultCode.NO_SUCH_OBJECT) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static boolean present(EmbeddedLdapServer directory, String dn) {
        try {
            return directory.getServer().getEntry(dn + "," + BASE_DN) != null;
        } catch (LDAPException e) {
            throw new IllegalStateException(e);
        }
    }

    private static LdapDirectories only(EdirectoryConnector connector) {
        return LdapDirectories.ofConnectors(Map.of(LdapDirectories.DEFAULT, connector), null);
    }

    @AfterAll
    static void stopDirectory() {
        if (server != null) {
            server.close();
        }
        if (other != null) {
            other.close();
        }
    }

    @Test
    @DisplayName("ldap.create should report failure rather than throw on a schema violation")
    void testCreateFailure() {
        LdapCreateStep create = new LdapCreateStep(directories);

        // inetOrgPerson requires sn; omitting it must fail
        StepOutcome outcome = create.execute(Map.of(
                "dn", "cn=broken,ou=users",
                "attributes", Map.of("cn", "broken")), false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.message()).containsIgnoringCase("failed");
    }

    @Test
    @DisplayName("ldap.verify should pass when the attributes match")
    void testVerifyMatches() {
        String dn = "cn=ada.verify,ou=users";
        new LdapCreateStep(directories).execute(Map.of(
                "dn", dn,
                "attributes", Map.of("cn", "ada.verify", "sn", "Lovelace", "givenName", "Ada")), false);

        StepOutcome outcome = new LdapVerifyStep(directories).execute(Map.of(
                "dn", dn,
                "expect", Map.of("givenName", "Ada", "sn", "Lovelace")), false);

        assertThat(outcome.success()).isTrue();
    }

    @Test
    @DisplayName("ldap.verify should fail and say what it saw when an attribute differs")
    void testVerifyMismatch() {
        String dn = "cn=grace.verify,ou=users";
        new LdapCreateStep(directories).execute(Map.of(
                "dn", dn,
                "attributes", Map.of("cn", "grace.verify", "sn", "Hopper", "givenName", "Grace")), false);

        StepOutcome outcome = new LdapVerifyStep(directories).execute(Map.of(
                "dn", dn,
                "expect", Map.of("givenName", "Ada")), false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.message()).contains(dn);
        assertThat(outcome.message()).containsIgnoringCase("givenName");
    }

    @Test
    @DisplayName("ldap.verify should fail when the entry does not exist")
    void testVerifyMissingEntry() {
        StepOutcome outcome = new LdapVerifyStep(directories).execute(Map.of(
                "dn", "cn=absent,ou=users",
                "expect", Map.of("givenName", "Ada")), false);

        assertThat(outcome.success()).isFalse();
    }

    @Test
    @DisplayName("ldap.verify should refuse to verify userPassword, without quoting a value or reading the directory")
    void testVerifyRejectsUserPassword() {
        for (Object expectation : List.of("S3cretValue!", Map.of("count", 0), Map.of("equals", "S3cretValue!"))) {
            StepOutcome outcome = noRequests(server, () -> new LdapVerifyStep(directories).execute(Map.of(
                    "dn", "cn=a,ou=users",
                    "expect", Map.of("USERPASSWORD", expectation)), false));

            assertThat(outcome.isFinal()).isTrue();
            assertThat(outcome.success()).isFalse();
            assertThat(outcome.message()).contains("'userPassword' cannot be verified")
                    .doesNotContain("S3cretValue!");
        }
    }

    @Test
    @DisplayName("Only the assertion step is retryable")
    void testRetryability() {
        assertThat(new LdapCreateStep(directories).retryable()).isFalse();
        assertThat(new LdapVerifyStep(directories).retryable()).isTrue();
        assertThat(new LdapCreateStep(directories).name()).isEqualTo("ldap.create");
        assertThat(new LdapVerifyStep(directories).name()).isEqualTo("ldap.verify");
    }

    @Test
    @DisplayName("ldap.verify should require only 'dn', leaving the expect-vs-exists choice "
            + "to rejectMalformedAssertion")
    void testVerifyRequiresOnlyDn() {
        LdapVerifyStep verify = new LdapVerifyStep(directories);

        // 'expect' is no longer unconditionally required: exists: is now a valid alternative
        // assertion. A typo like "expct" (with no exists: present either) is still caught,
        // not by requiredParams() anymore, but by rejectMalformedAssertion's "neither
        // supplied" branch, exercised in testVerifyRejectsNeitherExpectNorExists.
        // ITF-33: 'dn' or 'find', exactly one, checked in execute() before any I/O.
        assertThat(verify.requiredParams()).isEmpty();
        assertThat(verify.acceptedParams()).contains("dn", "find", "expect", "exists", "wait", "directory");
    }

    @Test
    @DisplayName("ldap.create should require 'dn' and also accept 'attributes'")
    void testCreateRequiredAndAcceptedParams() {
        LdapCreateStep create = new LdapCreateStep(directories);

        assertThat(create.requiredParams()).containsExactly("dn");
        // ITF-33 adds the Active Directory parameters password and enabled.
        assertThat(create.acceptedParams()).containsExactlyInAnyOrder("dn", "attributes", "directory", "password", "enabled");
    }

    @Test
    @DisplayName("ldap.create should return the DN it created, for as: to capture")
    void testCreateReturnsDn() {
        String dn = "cn=ada.value,ou=users";

        StepOutcome outcome = new LdapCreateStep(directories).execute(Map.of(
                "dn", dn,
                "attributes", Map.of("cn", "ada.value", "sn", "Lovelace")), false);

        assertThat(outcome.value()).isEqualTo(dn);
    }

    @Test
    @DisplayName("ldap.verify should return the entry's attributes when a capture is "
            + "requested, for as: to capture")
    void testVerifyReturnsAttributes() {
        String dn = "cn=grace.value,ou=users";
        new LdapCreateStep(directories).execute(Map.of(
                "dn", dn,
                "attributes", Map.of("cn", "grace.value", "sn", "Hopper", "givenName", "Grace")), false);

        StepOutcome outcome = new LdapVerifyStep(directories).execute(Map.of(
                "dn", dn,
                "expect", Map.of("givenName", "Grace")), true);

        assertThat(outcome.value()).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> attributes = (Map<String, Object>) outcome.value();
        assertThat(attributes).containsEntry("sn", "Hopper").containsEntry("givenName", "Grace");
    }

    @Test
    @DisplayName("ldap.verify reads the entry once per attempt and compares that read")
    void testVerifyReadsOnce() {
        String dn = addPerson(server, "cn=itf66.readsonce,ou=users", "givenName: Ada");
        try {
            long searches = server.searches();
            long requests = server.requests();

            StepOutcome outcome = new LdapVerifyStep(directories).execute(Map.of(
                    "dn", dn, "expect", Map.of("givenName", "Ada")), false);

            assertThat(outcome.success()).as(outcome.message()).isTrue();
            assertThat(outcome.value()).isNull();
            long searched = server.searches() - searches;
            assertThat(searched).as("searches: the entry is read once").isEqualTo(1);
            // the rest is the connection's bind: no compare, modify or second read
            assertThat(server.requests() - requests - searched).as("other requests").isEqualTo(1);
        } finally {
            remove(server, dn);
        }
    }

    @Test
    @DisplayName("ldap.verify fails with the read's message, and no capture or evidence, when the read fails")
    void testVerifyFailsWhenReadFails() {
        StepOutcome outcome = new LdapVerifyStep(directoryAt(CLOSED_PORT, BIND_PASSWORD)).execute(Map.of(
                "dn", "cn=x,ou=users", "expect", Map.of("givenName", "Ada")), true);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.value()).isNull();
        assertThat(outcome.evidence()).isNull();
        String read = connectorAt(CLOSED_PORT, BIND_PASSWORD).readAttributes("cn=x,ou=users").getMessage();
        assertThat(outcome.message()).isEqualTo("ldap.verify failed for cn=x,ou=users: " + read);
    }

    @Test
    @DisplayName("LDAP steps record what they wrote, read or deleted, with userPassword masked")
    void testLdapEvidence() {
        String dn = "cn=ada.evidence,ou=users";
        StepOutcome created = new LdapCreateStep(directories).execute(Map.of("dn", dn,
                "attributes", Map.of("cn", "ada.evidence", "sn", "Lovelace", "userPassword", "S3cret!")), false);
        LdapEvidence written = (LdapEvidence) created.evidence();
        assertThat(written.operation()).isEqualTo("create");
        assertThat(written.attributes()).containsEntry("userPassword", "***").containsEntry("sn", "Lovelace");

        StepOutcome updated = new LdapUpdateStep(directories).execute(Map.of("dn", dn,
                "attributes", Map.of("title", "Engineer")), false);
        assertThat(((LdapEvidence) updated.evidence()).operation()).isEqualTo("update");

        StepOutcome mismatch = new LdapVerifyStep(directories).execute(Map.of("dn", dn,
                "expect", Map.of("title", "Manager")), false);
        assertThat(mismatch.success()).isFalse();
        LdapEvidence read = (LdapEvidence) mismatch.evidence();
        assertThat(read.operation()).isEqualTo("read");
        assertThat(read.attributes()).containsEntry("title", "Engineer");

        StepOutcome exists = new LdapVerifyStep(directories).execute(Map.of("dn", dn, "exists", true), false);
        assertThat(((LdapEvidence) exists.evidence()).present()).isTrue();

        StepOutcome deleted = new LdapDeleteStep(directories).execute(Map.of("dn", dn), false);
        assertThat(((LdapEvidence) deleted.evidence()).operation()).isEqualTo("delete");

        StepOutcome missing = new LdapVerifyStep(directories).execute(Map.of("dn", dn,
                "expect", Map.of("title", "Engineer")), false);
        assertThat(((LdapEvidence) missing.evidence()).present()).isFalse();

        StepOutcome deleteMissing = new LdapDeleteStep(directories).execute(Map.of("dn", dn), false);
        assertThat(((LdapEvidence) deleteMissing.evidence()).present()).isFalse();
    }

    @Test
    @DisplayName("Final failures before any I/O record no evidence")
    void testNoEvidenceBeforeIo() {
        assertThat(new LdapVerifyStep(directories).execute(Map.of("dn", "cn=x,ou=users"), false).evidence()).isNull();
        assertThat(new LdapCreateStep(directories).execute(Map.of("dn", "cn=x,ou=users",
                "attributes", Map.of("cn", "x", "sn", "X", "ou", List.of())), false).evidence()).isNull();
    }

    @Test
    @DisplayName("A failed step should carry no captured value")
    void testFailureHasNoValue() {
        StepOutcome outcome = new LdapVerifyStep(directories).execute(Map.of(
                "dn", "cn=absent.value,ou=users",
                "expect", Map.of("givenName", "Ada")), false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.value()).isNull();
    }

    // ------------------------------------------------------------------
    // ldap.update (ITF-8 Task 2)
    // ------------------------------------------------------------------

    @Test
    @DisplayName("ldap.update should report failure rather than throw for a missing entry")
    void testUpdateMissingEntryFails() {
        LdapUpdateStep update = new LdapUpdateStep(directories);

        StepOutcome outcome = update.execute(
                Map.of("dn", "cn=nobody.here,ou=users", "attributes", Map.of("title", "X")), false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.message()).contains("ldap.update failed for")
                .contains("cn=nobody.here,ou=users");
    }

    @Test
    @DisplayName("ldap.update should bind the dn when a capture was requested")
    void testUpdateCaptureIsTheDn() {
        LdapCreateStep create = new LdapCreateStep(directories);
        LdapUpdateStep update = new LdapUpdateStep(directories);
        String dn = "cn=ada.capture,ou=users";

        create.execute(Map.of("dn", dn, "attributes",
                Map.of("cn", "ada.capture", "sn", "Lovelace")), false);

        StepOutcome outcome = update.execute(
                Map.of("dn", dn, "attributes", Map.of("title", "Engineer")), true);

        assertThat(outcome.success()).isTrue();
        assertThat(outcome.value()).isEqualTo(dn);
    }

    // ------------------------------------------------------------------
    // ldap.delete (ITF-8 Task 3)
    // ------------------------------------------------------------------

    @Test
    @DisplayName("ldap.delete should remove the entry")
    void testDeleteReturnsTheDn() {
        LdapCreateStep create = new LdapCreateStep(directories);
        LdapDeleteStep delete = new LdapDeleteStep(directories);
        String dn = "cn=ada.delete,ou=users";

        create.execute(Map.of("dn", dn, "attributes",
                Map.of("cn", "ada.delete", "sn", "Lovelace")), false);

        StepOutcome outcome = delete.execute(Map.of("dn", dn), false);

        assertThat(outcome.success()).isTrue();
        assertThat(connector.read(dn).isSuccess()).isFalse();
    }

    @Test
    @DisplayName("ldap.delete should fail for an entry that was never there")
    void testDeleteMissingEntryFails() {
        // LdapTemplate.unbind succeeds silently on a DN that does not exist, so without an
        // explicit existence check this step would report "deleted" having deleted nothing.
        LdapDeleteStep delete = new LdapDeleteStep(directories);

        StepOutcome outcome = delete.execute(Map.of("dn", "cn=never.existed,ou=users"), false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.message()).contains("cn=never.existed,ou=users");
    }

    @Test
    @DisplayName("ldap.delete should bind the dn when a capture was requested")
    void testDeleteCaptureIsTheDn() {
        LdapCreateStep create = new LdapCreateStep(directories);
        LdapDeleteStep delete = new LdapDeleteStep(directories);
        String dn = "cn=ada.deletecapture,ou=users";

        create.execute(Map.of("dn", dn, "attributes",
                Map.of("cn", "ada.deletecapture", "sn", "Lovelace")), false);

        StepOutcome outcome = delete.execute(Map.of("dn", dn), true);

        assertThat(outcome.success()).isTrue();
        assertThat(outcome.value()).isEqualTo(dn);
    }

    @Test
    @DisplayName("ldap.verify should fail rather than throw when expect itself is not a map")
    void testVerifyRejectsNonMapExpect() {
        // A scenario writing `expect: Engineer` (a scalar) where a map of attribute names to
        // expected values belongs used to throw a ClassCastException out of execute() — a
        // StepType.execute implementation must never throw. rest.verify and db.verify were
        // both fixed for exactly this; this closes the same gap in their remaining sibling.
        StepOutcome outcome = new LdapVerifyStep(directories).execute(Map.of(
                "dn", "cn=whoever,ou=users",
                "expect", "Engineer"), false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.message()).contains("expect");
    }

    @Test
    @DisplayName("ldap.verify should reject an expect block that asserts nothing")
    void testVerifyRejectsEmptyExpect() {
        LdapCreateStep create = new LdapCreateStep(directories);
        String dn = "cn=ada.vacuous,ou=users";
        create.execute(Map.of("dn", dn, "attributes",
                Map.of("cn", "ada.vacuous", "sn", "Lovelace")), false);

        // 'expect' being required catches a misspelled expct:, but a present-but-empty
        // expect: {} passed that check and reported "verified" having compared nothing.
        StepOutcome outcome = new LdapVerifyStep(directories).execute(
                Map.of("dn", dn, "expect", Map.of()), false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.message()).contains("verify nothing");
    }

    // ------------------------------------------------------------------
    // ldap.verify exists: (ITF-5 Task 1)
    // ------------------------------------------------------------------

    @Test
    @DisplayName("ldap.verify exists:false should pass once the entry is gone")
    void testVerifyExistsFalsePassesWhenAbsent() {
        StepOutcome outcome = new LdapVerifyStep(directories).execute(
                Map.of("dn", "cn=never.created,ou=users", "exists", false), false);

        assertThat(outcome.success()).isTrue();
    }

    @Test
    @DisplayName("ldap.verify exists:false should fail while the entry is still there")
    void testVerifyExistsFalseFailsWhenPresent() {
        LdapCreateStep create = new LdapCreateStep(directories);
        String dn = "cn=ada.stillhere,ou=users";
        create.execute(Map.of("dn", dn, "attributes",
                Map.of("cn", "ada.stillhere", "sn", "Lovelace")), false);

        StepOutcome outcome = new LdapVerifyStep(directories).execute(
                Map.of("dn", dn, "exists", false), false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.message()).contains(dn);
    }

    @Test
    @DisplayName("ldap.verify exists:true should pass without asserting attributes")
    void testVerifyExistsTruePassesWhenPresent() {
        LdapCreateStep create = new LdapCreateStep(directories);
        String dn = "cn=ada.present,ou=users";
        create.execute(Map.of("dn", dn, "attributes",
                Map.of("cn", "ada.present", "sn", "Lovelace")), false);

        StepOutcome outcome = new LdapVerifyStep(directories).execute(
                Map.of("dn", dn, "exists", true), false);

        assertThat(outcome.success()).isTrue();
    }

    @Test
    @DisplayName("ldap.verify exists:true should fail when the entry is absent")
    void testVerifyExistsTrueFailsWhenAbsent() {
        StepOutcome outcome = new LdapVerifyStep(directories).execute(
                Map.of("dn", "cn=not.there,ou=users", "exists", true), false);

        assertThat(outcome.success()).isFalse();
    }

    @Test
    @DisplayName("ldap.verify should reject expect and exists supplied together")
    void testVerifyRejectsExpectAndExistsTogether() {
        // expect already implies existence, so supplying both says nothing about intent.
        StepOutcome outcome = new LdapVerifyStep(directories).execute(Map.of(
                "dn", "cn=ada,ou=users",
                "expect", Map.of("sn", "Lovelace"),
                "exists", true), false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.message()).contains("expect").contains("exists");
    }

    @Test
    @DisplayName("ldap.verify should reject neither expect nor exists")
    void testVerifyRejectsNeitherExpectNorExists() {
        // The vacuous-assertion trap: making expect optional means "neither supplied"
        // must fail, or the step verifies nothing at all.
        StepOutcome outcome = new LdapVerifyStep(directories).execute(
                Map.of("dn", "cn=ada,ou=users"), false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.message()).contains("expect").contains("exists");
    }

    @Test
    @DisplayName("ldap.verify should reject a null expected value inside expect rather than "
            + "treat it as a match against an absent attribute")
    void testVerifyRejectsNullValueInsideExpect() {
        // The eighth occurrence of the vacuous-assertion class: EdirectoryConnector.valuesEqual
        // treats (null, null) as equal, so expect: { titel: null } (a typo written without a
        // value) or the deliberate-but-wrong expect: { telephoneNumber: null } both compare
        // equal against an attribute the entry does not have, and the step reports "verified"
        // having compared nothing. Map.of() cannot hold a null value — that is exactly why
        // earlier test rounds never caught this — so a HashMap is required here.
        LdapCreateStep create = new LdapCreateStep(directories);
        String dn = "cn=ada.nullexpect,ou=users";
        create.execute(Map.of("dn", dn, "attributes",
                Map.of("cn", "ada.nullexpect", "sn", "Lovelace")), false);

        Map<String, Object> expect = new HashMap<>();
        expect.put("title", null);
        Map<String, Object> params = new HashMap<>();
        params.put("dn", dn);
        params.put("expect", expect);

        StepOutcome outcome = new LdapVerifyStep(directories).execute(params, false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.message()).contains(dn).containsIgnoringCase("title");
    }

    @Test
    @DisplayName("ldap.verify should reject a non-boolean exists")
    void testVerifyRejectsNonBooleanExists() {
        StepOutcome outcome = new LdapVerifyStep(directories).execute(
                Map.of("dn", "cn=ada,ou=users", "exists", "yes"), false);

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.message()).contains("exists");
    }

    @Test
    @DisplayName("ldap.create registers nothing: the entry is still there after the step")
    void testCreateLeavesTheEntry() {
        LdapCreateStep create = new LdapCreateStep(directories);
        String dn = "cn=ada.stays,ou=users";

        StepOutcome outcome = create.execute(Map.of(
                "dn", dn,
                "attributes", Map.of("cn", "ada.stays", "sn", "Lovelace", "givenName", "Ada")), false);

        assertThat(outcome.success()).isTrue();
        assertThat(outcome.value()).isEqualTo(dn);
        assertThat(connector.read(dn).isSuccess()).isTrue();

        connector.delete(dn);   // tidy the shared directory; nothing else will
    }

    @Test
    @DisplayName("A malformed ldap.verify is a final failure; a missing entry is not")
    void testLdapVerifyFinalFailures() {
        LdapVerifyStep verify = new LdapVerifyStep(directories);

        assertThat(verify.execute(Map.of("dn", "cn=x,ou=users", "expect", Map.of("cn", "x"), "exists", true), false)
                .isFinal()).isTrue();
        assertThat(verify.execute(Map.of("dn", "cn=x,ou=users"), false).isFinal()).isTrue();
        assertThat(verify.execute(Map.of("dn", "cn=x,ou=users", "exists", "yes"), false).isFinal()).isTrue();
        assertThat(verify.execute(Map.of("dn", "cn=x,ou=users", "expect", Map.of()), false).isFinal()).isTrue();

        StepOutcome missing = verify.execute(Map.of("dn", "cn=nobody-itf26,ou=users", "exists", true), false);
        assertThat(missing.success()).isFalse();
        assertThat(missing.isFinal()).isFalse();
    }

    @Test
    @DisplayName("directory: selects that directory's connector, and messages name it when several are configured")
    void testDirectorySelectsConnector() {
        String dn = "cn=itf66.select,ou=users";
        try {
            StepOutcome outcome = noRequests(server, () -> new LdapCreateStep(two("a")).execute(Map.of(
                    "directory", "b", "dn", dn, "attributes", Map.of("cn", "itf66.select", "sn", "X")), false));

            assertThat(outcome.success()).as(outcome.message()).isTrue();
            assertThat(outcome.message()).isEqualTo("created " + dn + " in directory 'b'");
            assertThat(present(other, dn)).isTrue();
            assertThat(present(server, dn)).isFalse();
        } finally {
            remove(other, dn);
        }
    }

    @Test
    @DisplayName("Without directory:, the default directory is used")
    void testDefaultDirectoryUsed() {
        String dn = addPerson(other, "cn=itf66.default,ou=users");
        try {
            StepOutcome outcome = noRequests(server, () -> new LdapDeleteStep(two("b")).execute(Map.of("dn", dn), false));

            assertThat(outcome.success()).as(outcome.message()).isTrue();
            assertThat(outcome.message()).isEqualTo("deleted " + dn + " in directory 'b'");
            assertThat(present(other, dn)).isFalse();
        } finally {
            remove(other, dn);
        }
    }

    @Test
    @DisplayName("An unknown directory is a final failure, listing the configured ones")
    void testUnknownDirectoryIsFinal() {
        LdapDirectories two = LdapDirectories.ofConnectors(Map.of("ad", connector, "default", connector), null);

        StepOutcome outcome = noRequests(server, () -> new LdapVerifyStep(two).execute(Map.of(
                "directory", "adx", "dn", "cn=x,ou=users", "exists", true), false));

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.isFinal()).isTrue();
        assertThat(outcome.message()).isEqualTo("ldap.verify: unknown directory 'adx'. Configured directories: [ad, default]");
    }

    @Test
    @DisplayName("No directory: and no default is a final failure")
    void testNoDefaultIsFinal() {
        LdapDirectories two = LdapDirectories.ofConnectors(Map.of("ad", connector, "edir", connector), null);

        StepOutcome outcome = noRequests(server, () -> new LdapUpdateStep(two).execute(Map.of(
                "dn", "cn=x,ou=users", "attributes", Map.of("title", "T")), false));

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.isFinal()).isTrue();
        assertThat(outcome.message()).isEqualTo("ldap.update: name a directory; there is no default."
                + " Configured directories: [ad, edir]");
    }

    @Test
    @DisplayName("Every ldap.* step accepts directory:")
    void testDirectoryAccepted() {
        for (StepType step : List.of(new LdapCreateStep(directories), new LdapVerifyStep(directories),
                new LdapUpdateStep(directories), new LdapDeleteStep(directories))) {
            assertThat(step.acceptedParams()).as(step.name()).contains("directory");
        }
    }

    // ------------------------------------------------------------------
    // ITF-38: multi-valued attributes
    // ------------------------------------------------------------------

    @Test
    @DisplayName("ldap.create writes lists as several values, built-in attributes included, and ldap.verify matches them")
    void testCreateAndVerifyLists() {
        String dn = "cn=ada.multi,ou=users";
        StepOutcome created = new LdapCreateStep(directories).execute(Map.of(
                "dn", dn,
                "attributes", Map.of("cn", "ada.multi", "sn", "Lovelace",
                        "ou", List.of("Engineering", "Security"),
                        "seeAlso", List.of("cn=a,ou=groups,dc=test,dc=com", "cn=b,ou=groups,dc=test,dc=com"))),
                false);
        assertThat(created.success()).as(created.message()).isTrue();

        StepOutcome verified = new LdapVerifyStep(directories).execute(Map.of(
                "dn", dn,
                "expect", Map.of(
                        "ou", List.of("Security", "Engineering"),
                        "seeAlso", Map.of("contains", "CN=A,OU=Groups,DC=test,DC=com",
                                "excludes", "cn=c,ou=groups,dc=test,dc=com"))), true);

        assertThat(verified.success()).as(verified.message()).isTrue();
        @SuppressWarnings("unchecked")
        Map<String, Object> captured = (Map<String, Object>) verified.value();
        assertThat(captured.get("dn")).isEqualTo(dn);
        assertThat((List<?>) captured.get("ou")).map(String::valueOf)
                .containsExactlyInAnyOrder("Engineering", "Security");
        assertThat(captured.get("sn")).isEqualTo("Lovelace");

        connector.delete(dn);
    }

    @Test
    @DisplayName("ldap.update writes a list as several values and an empty list removes the attribute")
    void testUpdateLists() {
        String dn = "cn=ada.multiupdate,ou=users";
        new LdapCreateStep(directories).execute(Map.of("dn", dn,
                "attributes", Map.of("cn", "ada.multiupdate", "sn", "Lovelace")), false);

        assertThat(new LdapUpdateStep(directories).execute(Map.of("dn", dn,
                "attributes", Map.of("ou", List.of("A", "B"))), false).success()).isTrue();
        assertThat(new LdapVerifyStep(directories).execute(Map.of("dn", dn,
                "expect", Map.of("ou", List.of("B", "A"))), false).success()).isTrue();

        assertThat(new LdapUpdateStep(directories).execute(Map.of("dn", dn,
                "attributes", Map.of("ou", List.of())), false).success()).isTrue();
        assertThat(new LdapVerifyStep(directories).execute(Map.of("dn", dn,
                "expect", Map.of("ou", Map.of("excludes", List.of("A", "B")))), false).success()).isTrue();
        assertThat(connector.readAttributes(dn).getData().orElseThrow()).doesNotContainKey("ou");

        connector.delete(dn);
    }

    @Test
    @DisplayName("ldap.create rejects an empty list, and both write steps reject null, map or list items, without calling the directory")
    void testWriteStepsRejectMalformedLists() {
        StepOutcome empty = noRequests(server, () -> new LdapCreateStep(directories).execute(Map.of("dn", "cn=x,ou=users",
                "attributes", Map.of("cn", "x", "sn", "X", "ou", List.of())), false));
        assertThat(empty.success()).isFalse();
        assertThat(empty.message()).isEqualTo(
                "ldap.create for cn=x,ou=users: attribute 'ou' has an empty list; there is nothing to write");

        StepOutcome nested = noRequests(server, () -> new LdapCreateStep(directories).execute(Map.of("dn", "cn=x,ou=users",
                "attributes", Map.of("cn", "x", "sn", "X", "ou", List.of("A", List.of("B")))), false));
        assertThat(nested.success()).isFalse();
        assertThat(nested.message()).isEqualTo("ldap.create for cn=x,ou=users: attribute 'ou' "
                + "has a null, map or list value inside its list; give plain values");

        StepOutcome updateNested = noRequests(server, () -> new LdapUpdateStep(directories).execute(Map.of("dn", "cn=x,ou=users",
                "attributes", Map.of("ou", List.of(Map.of("a", "b")))), false));
        assertThat(updateNested.success()).isFalse();
        assertThat(updateNested.message()).isEqualTo("ldap.update for cn=x,ou=users: attribute 'ou' "
                + "has a null, map or list value inside its list; give plain values");
    }

    @Test
    @DisplayName("A malformed matcher in ldap.verify is a final failure before the directory is called")
    void testVerifyRejectsMalformedMatchers() {
        LdapVerifyStep verify = new LdapVerifyStep(directories);

        Map<Object, String> cases = new java.util.LinkedHashMap<>();
        cases.put(List.of(), "is an empty list, which a misspelled attribute name would also satisfy; "
                + "to assert values are absent use { excludes: [...] }");
        cases.put(Map.of("contain", "a"), "has unknown matcher keys [contain]; use equals, contains, excludes, count, matches or ignoreCase");
        cases.put(Map.of(), "is an empty map; use equals, contains, excludes, count, matches or ignoreCase");
        cases.put(Map.of("excludes", List.of()), "has an empty 'excludes'");
        cases.put(Map.of("contains", List.of("a", List.of("b"))),
                "has a null, map or list value in 'contains'; give plain values");
        cases.put(List.of("a", Map.of()), "has a null, map or list value inside its list; give plain values");
        cases.put(Map.of("contains", "cn=a,o=x", "excludes", "CN=A,O=X"),
                "lists [cn=a,o=x] in both 'contains' and 'excludes'");

        cases.forEach((expected, problem) -> {
            StepOutcome outcome = noRequests(server, () -> verify.execute(Map.of("dn", "cn=x,ou=users",
                    "expect", Map.of("groupMembership", expected)), false));
            assertThat(outcome.success()).as(problem).isFalse();
            assertThat(outcome.isFinal()).as(problem).isTrue();
            assertThat(outcome.message()).isEqualTo(
                    "ldap.verify for cn=x,ou=users: attribute 'groupMembership' " + problem);
        });
    }

    @Test
    @DisplayName("ldap.update adds and removes single values, records them as written, and reports strict failures")
    void testUpdateAddRemove() {
        String dn = "cn=ada.addremove,ou=users";
        String a = "cn=a,ou=groups,dc=test,dc=com";
        String b = "cn=b,ou=groups,dc=test,dc=com";
        new LdapCreateStep(directories).execute(Map.of("dn", dn,
                "attributes", Map.of("cn", "ada.addremove", "sn", "Lovelace", "seeAlso", List.of(a))), false);

        StepOutcome updated = new LdapUpdateStep(directories).execute(Map.of("dn", dn,
                "attributes", Map.of("seeAlso", Map.of("add", b, "remove", a))), false);
        assertThat(updated.success()).as(updated.message()).isTrue();
        assertThat(String.valueOf(((LdapEvidence) updated.evidence()).attributes().get("seeAlso"))).contains("add");
        assertThat(new LdapVerifyStep(directories).execute(Map.of("dn", dn,
                "expect", Map.of("seeAlso", Map.of("equals", b, "count", 1))), false).success()).isTrue();

        StepOutcome refused = new LdapUpdateStep(directories).execute(Map.of("dn", dn,
                "attributes", Map.of("seeAlso", Map.of("add", b))), false);
        assertThat(refused.success()).isFalse();
        assertThat(refused.message())
                .isEqualTo("ldap.update failed for " + dn + ": cannot add [" + b + "] to seeAlso: the entry already has it");

        connector.delete(dn);
    }

    @Test
    @DisplayName("Malformed add/remove fails before the directory is called; ldap.create refuses add/remove")
    void testAddRemoveRejectedBeforeIo() {
        StepOutcome empty = noRequests(server, () -> new LdapUpdateStep(directories).execute(Map.of("dn", "cn=x,ou=users",
                "attributes", Map.of("seeAlso", Map.of("add", List.of()))), false));
        assertThat(empty.message()).isEqualTo("ldap.update for cn=x,ou=users: attribute 'seeAlso' has an empty 'add'");

        StepOutcome unknown = noRequests(server, () -> new LdapUpdateStep(directories).execute(Map.of("dn", "cn=x,ou=users",
                "attributes", Map.of("seeAlso", Map.of("append", "a"))), false));
        assertThat(unknown.message())
                .isEqualTo("ldap.update for cn=x,ou=users: attribute 'seeAlso' has unknown keys [append]; use add and/or remove");

        StepOutcome create = noRequests(server, () -> new LdapCreateStep(directories).execute(Map.of("dn", "cn=x,ou=users",
                "attributes", Map.of("cn", "x", "sn", "X", "seeAlso", Map.of("add", "a"))), false));
        assertThat(create.message())
                .isEqualTo("ldap.create for cn=x,ou=users: attribute 'seeAlso' uses add/remove, which only apply to ldap.update");
    }

    @Test
    @DisplayName("ldap.update's overlap message never quotes a secret value")
    void testSecretOverlapNotQuoted() {
        StepOutcome outcome = noRequests(server, () -> new LdapUpdateStep(directories).execute(Map.of(
                "dn", "cn=x,ou=users",
                "attributes", Map.of("userPassword", Map.of("add", "S3cret!", "remove", "S3cret!"))), false));

        assertThat(outcome.success()).isFalse();
        assertThat(outcome.message()).doesNotContain("S3cret!")
                .isEqualTo("ldap.update for cn=x,ou=users: attribute 'userPassword' lists the same value in both 'add' and 'remove'");
    }

    @Test
    @DisplayName("ldap.verify renders its failure in Spanish with the external text unchanged")
    void testVerifyFailureRendersInSpanish() {
        StepOutcome outcome = new LdapVerifyStep(directoryAt(CLOSED_PORT, BIND_PASSWORD)).execute(Map.of(
                "dn", "cn=x,ou=users", "expect", Map.of("givenName", "Ada")), false);

        String english = "ldap.verify failed for cn=x,ou=users: Failed to read entry: ";
        assertThat(outcome.message()).startsWith(english);
        assertThat(Messages.render(outcome.detail(), Locale.of("es")))
                .isEqualTo("ldap.verify falló para cn=x,ou=users: No se pudo leer la entrada: "
                        + outcome.message().substring(english.length()));
        assertThat(Messages.render(outcome.detail(), Locale.ENGLISH)).isEqualTo(outcome.message());
    }

    @Test
    @DisplayName("ldap steps name the directory in Spanish when more than one is configured")
    void testDirectorySuffixRendersInSpanish() {
        StepOutcome outcome = noRequests(other, () -> new LdapDeleteStep(two("a")).execute(Map.of("dn", "cn=x"), false));

        assertThat(Messages.render(outcome.detail(), Locale.of("es")))
                .isEqualTo("ldap.delete no encontró ninguna entrada en cn=x en el directorio 'a' para eliminar");
        assertThat(outcome.message())
                .isEqualTo("ldap.delete found no entry at cn=x in directory 'a' to delete");
    }

    private static String spanish(StepOutcome outcome) {
        return Messages.render(outcome.detail(), Locale.of("es"));
    }

    @Test
    @DisplayName("ldap.verify renders a value mismatch in Spanish, from the matcher's structured problem")
    void testVerifyMismatchRendersInSpanish() {
        String dn = addPerson(server, "cn=itf66.mismatch,ou=users", "givenName: Ada");
        try {
            StepOutcome outcome = new LdapVerifyStep(directories).execute(Map.of(
                    "dn", dn, "expect", Map.of("givenName", "Grace")), false);

            assertThat(spanish(outcome))
                    .isEqualTo("ldap.verify falló para " + dn + ": Atributo 'givenName': esperado=Grace, real=Ada");
            assertThat(outcome.message())
                    .isEqualTo("ldap.verify failed for " + dn + ": Attribute 'givenName': expected=Grace, actual=Ada");
        } finally {
            remove(server, dn);
        }
    }

    @Test
    @DisplayName("ldap.verify renders a malformed matcher in Spanish")
    void testVerifyShapeRendersInSpanish() {
        StepOutcome outcome = noRequests(server, () -> new LdapVerifyStep(directories).execute(Map.of(
                "dn", "cn=x,ou=users", "expect", Map.of("title", Map.of())), false));

        assertThat(spanish(outcome)).isEqualTo("ldap.verify para cn=x,ou=users: el atributo 'title' es un mapa vacío; "
                + "use equals, contains, excludes, count, matches o ignoreCase");
    }

    @Test
    @DisplayName("ldap.create renders a directory failure in Spanish")
    void testCreateFailureRendersInSpanish() {
        StepOutcome outcome = new LdapCreateStep(directoryAt(CLOSED_PORT, BIND_PASSWORD)).execute(Map.of(
                "dn", "cn=x,ou=users", "attributes", Map.of("sn", "X")), false);

        String english = "ldap.create failed for cn=x,ou=users: Failed to create user: ";
        assertThat(outcome.message()).startsWith(english);
        assertThat(spanish(outcome)).isEqualTo("ldap.create falló para cn=x,ou=users: No se pudo crear el usuario: "
                + outcome.message().substring(english.length()));
    }

    @Test
    @DisplayName("ldap.update renders its failures in Spanish")
    void testUpdateRendersInSpanish() {
        LdapUpdateStep update = new LdapUpdateStep(directories);

        assertThat(spanish(noRequests(server, () -> update.execute(Map.of("dn", "cn=x,ou=users", "attributes", Map.of()), false))))
                .isEqualTo("ldap.update para cn=x,ou=users no tiene nada que cambiar: indica attributes, password o enabled");
    }

    @Test
    @DisplayName("LDAP list checks render in Spanish, including a malformed add/remove change")
    void testListProblemsRenderInSpanish() {
        StepOutcome empty = noRequests(server, () -> new LdapCreateStep(directories).execute(Map.of(
                "dn", "cn=x,ou=users", "attributes", Map.of("ou", List.of())), false));
        StepOutcome change = noRequests(server, () -> new LdapUpdateStep(directories).execute(Map.of(
                "dn", "cn=x,ou=users", "attributes", Map.of("seeAlso", Map.of())), false));

        assertThat(spanish(empty)).isEqualTo(
                "ldap.create para cn=x,ou=users: el atributo 'ou' tiene una lista vacía; no hay nada que escribir");
        assertThat(spanish(change)).isEqualTo(
                "ldap.update para cn=x,ou=users: el atributo 'seeAlso' es un mapa vacío; use add y/o remove");
    }

    @Test
    @DisplayName("The directory connector's own frames render in Spanish, the server text unchanged")
    void testConnectorFramesRenderInSpanish() {
        String dn = "cn=ada.frames,ou=users";
        String b = "cn=b,ou=groups,dc=test,dc=com";
        Map<String, Object> attributes = Map.of("cn", "ada.frames", "sn", "Lovelace", "seeAlso", List.of(b));
        new LdapCreateStep(directories).execute(Map.of("dn", dn, "attributes", attributes), false);

        StepOutcome again = new LdapCreateStep(directories).execute(Map.of("dn", dn, "attributes", attributes), false);
        assertThat(again.message()).startsWith("ldap.create failed for " + dn + ": Failed to create user: ");
        String server = again.message().substring(("ldap.create failed for " + dn + ": Failed to create user: ").length());
        assertThat(spanish(again)).isEqualTo("ldap.create falló para " + dn + ": No se pudo crear el usuario: " + server);

        StepOutcome refused = new LdapUpdateStep(directories).execute(Map.of("dn", dn,
                "attributes", Map.of("seeAlso", Map.of("add", b))), false);
        assertThat(refused.message())
                .isEqualTo("ldap.update failed for " + dn + ": cannot add [" + b + "] to seeAlso: the entry already has it");
        assertThat(spanish(refused))
                .isEqualTo("ldap.update falló para " + dn + ": no se puede agregar [" + b + "] a seeAlso: la entrada ya lo tiene");

        connector.delete(dn);
        StepOutcome absent = new LdapVerifyStep(directories).execute(Map.of("dn", dn,
                "expect", Map.of("sn", "Lovelace")), false);
        assertThat(absent.message()).isEqualTo("ldap.verify failed for " + dn + ": Entry not found: " + dn);
        assertThat(spanish(absent)).isEqualTo("ldap.verify falló para " + dn + ": No se encontró la entrada: " + dn);
    }

    @Test
    @DisplayName("A refused ldap.update reads the entry once, and its keyed message reuses that read")
    void testRefusedUpdateReadsEntryOnce() {
        String dn = "cn=ada.once,ou=users";
        String b = "cn=b,ou=groups,dc=test,dc=com";
        new LdapCreateStep(directories).execute(Map.of("dn", dn,
                "attributes", Map.of("cn", "ada.once", "sn", "Lovelace", "seeAlso", List.of(b))), false);
        long searches = server.searches();
        long requests = server.requests();

        StepOutcome refused = new LdapUpdateStep(directories).execute(Map.of("dn", dn,
                "attributes", Map.of("seeAlso", Map.of("add", b))), false);
        long searched = server.searches() - searches;
        long received = server.requests() - requests;

        assertThat(refused.message())
                .isEqualTo("ldap.update failed for " + dn + ": cannot add [" + b + "] to seeAlso: the entry already has it");
        assertThat(spanish(refused))
                .isEqualTo("ldap.update falló para " + dn + ": no se puede agregar [" + b + "] a seeAlso: la entrada ya lo tiene");
        assertThat(searched).as("searches: the entry is read once").isEqualTo(1);
        // The rest: the one modify the server refuses (the value exists), and a bind for each of the
        // two connections, the modify's and the read's (LdapContextSource is not pooled).
        assertThat(received - searched).as("other requests").isEqualTo(3);
        assertThat(connector.readAttributes(dn).getData().orElseThrow().get("seeAlso")).as("the refused add changed nothing")
                .isEqualTo(b);
        connector.delete(dn);
    }

    private static LdapDirectories directoryAt(String url, String password) {
        return only(connectorAt(url, password));
    }

    @Test
    @DisplayName("Failure kinds: a mismatch or an existing entry is a finding")
    void testFindingKinds() {
        String dn = "cn=kind.finding,ou=users";
        Map<String, Object> attributes = Map.of("cn", "kind.finding", "sn", "Kind", "givenName", "Ada");
        assertThat(new LdapCreateStep(directories).execute(Map.of("dn", dn, "attributes", attributes), false)
                .success()).isTrue();

        StepOutcome mismatch = new LdapVerifyStep(directories).execute(Map.of(
                "dn", dn, "expect", Map.of("givenName", "Grace")), false);
        assertThat(mismatch.success()).isFalse();
        assertThat(mismatch.kind()).isEqualTo(FailureKind.FINDING);

        StepOutcome exists = new LdapCreateStep(directories).execute(Map.of("dn", dn, "attributes", attributes), false);
        assertThat(exists.success()).isFalse();
        assertThat(exists.kind()).as(exists.message()).isEqualTo(FailureKind.FINDING);

        StepOutcome absent = new LdapVerifyStep(directories).execute(Map.of(
                "dn", "cn=kind.nobody,ou=users", "expect", Map.of("sn", "x")), false);
        assertThat(absent.success()).isFalse();
        assertThat(absent.kind()).isEqualTo(FailureKind.FINDING);
    }

    @Test
    @DisplayName("Failure kinds: a closed port or a rejected bind is a setup problem")
    void testSetupKinds() {
        LdapDirectories closed = directoryAt("ldap://localhost:1", BIND_PASSWORD);
        StepOutcome unreachable = new LdapVerifyStep(closed).execute(Map.of(
                "dn", "cn=anyone,ou=users", "expect", Map.of("sn", "x")), false);
        assertThat(unreachable.success()).isFalse();
        assertThat(unreachable.kind()).as(unreachable.message()).isEqualTo(FailureKind.SETUP);

        StepOutcome unreachableCreate = new LdapCreateStep(closed).execute(Map.of(
                "dn", "cn=anyone,ou=users", "attributes", Map.of("cn", "anyone", "sn", "x")), false);
        assertThat(unreachableCreate.kind()).as(unreachableCreate.message()).isEqualTo(FailureKind.SETUP);

        LdapDirectories rejected = directoryAt(server.getUrl(), "wrong-fake-password");
        StepOutcome refused = new LdapVerifyStep(rejected).execute(Map.of(
                "dn", "cn=anyone,ou=users", "expect", Map.of("sn", "x")), false);
        assertThat(refused.success()).isFalse();
        assertThat(refused.kind()).as(refused.message()).isEqualTo(FailureKind.SETUP);

        StepOutcome refusedExists = new LdapVerifyStep(rejected).execute(Map.of(
                "dn", "cn=anyone,ou=users", "exists", false), false);
        assertThat(refusedExists.kind()).as(refusedExists.message()).isEqualTo(FailureKind.SETUP);

        StepOutcome refusedDelete = new LdapDeleteStep(rejected).execute(Map.of("dn", "cn=anyone,ou=users"), false);
        assertThat(refusedDelete.kind()).as(refusedDelete.message()).isEqualTo(FailureKind.SETUP);

        StepOutcome refusedUpdate = new LdapUpdateStep(rejected).execute(Map.of(
                "dn", "cn=anyone,ou=users", "attributes", Map.of("sn", "y")), false);
        assertThat(refusedUpdate.kind()).as(refusedUpdate.message()).isEqualTo(FailureKind.SETUP);
    }

    @Test
    @DisplayName("Failure kinds: malformed ldap.create and ldap.update parameters are final setup problems")
    void testMalformedKinds() {
        StepOutcome noAttributes = new LdapUpdateStep(directories).execute(Map.of(
                "dn", "cn=kind.shape,ou=users", "attributes", Map.of()), false);
        assertThat(noAttributes.success()).isFalse();
        assertThat(noAttributes.isFinal()).isTrue();
        assertThat(noAttributes.kind()).isEqualTo(com.idm.test.engine.spi.FailureKind.SETUP);

        java.util.List<Object> withNull = new java.util.ArrayList<>();
        withNull.add(null);
        StepOutcome badUpdateList = new LdapUpdateStep(directories).execute(Map.of(
                "dn", "cn=kind.shape,ou=users", "attributes", Map.of("mail", withNull)), false);
        assertThat(badUpdateList.success()).isFalse();
        assertThat(badUpdateList.kind()).as(badUpdateList.message()).isEqualTo(com.idm.test.engine.spi.FailureKind.SETUP);

        StepOutcome badCreateList = new LdapCreateStep(directories).execute(Map.of(
                "dn", "cn=kind.shape,ou=users",
                "attributes", Map.of("cn", "kind.shape", "sn", "S", "mail", withNull)), false);
        assertThat(badCreateList.success()).isFalse();
        assertThat(badCreateList.kind()).as(badCreateList.message()).isEqualTo(com.idm.test.engine.spi.FailureKind.SETUP);
    }

    @Test
    @DisplayName("ldap.verify reports expected and found per attribute, null when the attribute is absent")
    void testVerifyChecks() {
        String dn = addPerson(server, "cn=itf66.checks,ou=users");
        try {
            Map<String, Object> expect = new LinkedHashMap<>();
            expect.put("sn", "X");
            expect.put("seeAlso", Map.of("contains", "cn=Finance,ou=groups"));

            StepOutcome outcome = new LdapVerifyStep(directories).execute(Map.of("dn", dn, "expect", expect), false);

            assertThat(outcome.success()).isFalse();
            assertThat(outcome.message()).contains("seeAlso");
            assertThat(outcome.checks()).containsExactly(
                    new Check("sn", "X", "X", true),
                    new Check("seeAlso", "contains cn=Finance,ou=groups", null, false));
        } finally {
            remove(server, dn);
        }
    }

    @Test
    @DisplayName("ldap.verify checks render lists and matchers, and cover every attribute when the step passes")
    void testVerifyChecksRenderValues() {
        String dn = addPerson(server, "cn=itf66.render,ou=users", "mail: a@x.test", "mail: b@x.test");
        try {
            Map<String, Object> matcher = new LinkedHashMap<>();
            matcher.put("contains", List.of("a@x.test", "b@x.test"));
            matcher.put("count", 2);
            Map<String, Object> expect = new LinkedHashMap<>();
            expect.put("mail", matcher);
            expect.put("sn", List.of("X"));

            StepOutcome outcome = new LdapVerifyStep(directories).execute(Map.of("dn", dn, "expect", expect), false);

            assertThat(outcome.success()).as(outcome.message()).isTrue();
            assertThat(outcome.checks()).containsExactly(
                    new Check("mail", "contains [a@x.test, b@x.test]; count 2", "[a@x.test, b@x.test]", true),
                    new Check("sn", "[X]", "X", true));
        } finally {
            remove(server, dn);
        }
    }

    @Test
    @DisplayName("ldap.verify checks never carry a secret attribute's values")
    void testVerifyChecksMaskSecrets() {
        String dn = addPerson(server, "cn=itf66.secret,ou=users",
                "objectClass: extensibleObject", "secretAnswer: Actual-Value-1");
        try {
            StepOutcome outcome = new LdapVerifyStep(directories).execute(Map.of(
                    "dn", dn, "expect", Map.of("secretAnswer", "Expected-Value-1")), false);

            assertThat(outcome.success()).isFalse();
            assertThat(outcome.checks()).containsExactly(new Check("secretAnswer", "••••", "••••", false));

            StepOutcome password = new LdapVerifyStep(directories).execute(Map.of(
                    "dn", dn, "expect", Map.of("userPassword", "S3cretValue!")), false);
            assertThat(password.isFinal()).isTrue();
            assertThat(password.checks()).isEmpty();
        } finally {
            remove(server, dn);
        }
    }

    // ----- find: (ITF-33) -----

    @Test
    @DisplayName("ldap.verify finds the entry by attribute and captures its dn")
    void testVerifyByFind() {
        String dn = addPerson(server, "cn=find.verify,ou=users", "uid: find-verify-1");
        try {
            StepOutcome outcome = new LdapVerifyStep(directories).execute(Map.of(
                    "find", Map.of("uid", "find-verify-1"), "expect", Map.of("sn", "X")), true);
            assertThat(outcome.success()).as(outcome.message()).isTrue();
            assertThat(outcome.message()).contains(dn).contains("uid=find-verify-1");
            assertThat(((Map<?, ?>) outcome.value()).get("dn")).isEqualTo(dn);
        } finally {
            remove(server, dn);
        }
    }

    @Test
    @DisplayName("find: with no match is a failure wait: retries, with the search as evidence")
    void testFindNoneIsRetryable() {
        StepOutcome outcome = new LdapVerifyStep(directories).execute(Map.of(
                "find", Map.of("uid", "nobody-has-this"), "expect", Map.of("sn", "X")), false);
        assertThat(outcome.success()).isFalse();
        assertThat(outcome.isFinal()).isFalse();
        assertThat(outcome.message()).contains("uid=nobody-has-this");
        LdapEvidence evidence = (LdapEvidence) outcome.evidence();
        assertThat(evidence.find()).isEqualTo("uid=nobody-has-this");
        assertThat(evidence.dn()).isNull();
        assertThat(evidence.present()).isFalse();
    }

    @Test
    @DisplayName("find: with two matches is final and names both")
    void testFindManyIsFinal() {
        String a = addPerson(server, "cn=find.twin.a,ou=users", "uid: find-twin");
        String b = addPerson(server, "cn=find.twin.b,ou=users", "uid: find-twin");
        try {
            StepOutcome outcome = new LdapVerifyStep(directories).execute(Map.of(
                    "find", Map.of("uid", "find-twin"), "expect", Map.of("sn", "X")), false);
            assertThat(outcome.success()).isFalse();
            assertThat(outcome.isFinal()).isTrue();
            assertThat(outcome.message()).contains(a).contains(b);
        } finally {
            remove(server, a);
            remove(server, b);
        }
    }

    @Test
    @DisplayName("dn: and find: together are refused before any I/O")
    void testDnAndFindRefusedBeforeIo() {
        StepOutcome verify = noRequests(server, () -> new LdapVerifyStep(directories).execute(Map.of(
                "dn", "cn=x,ou=users", "find", Map.of("uid", "x"), "expect", Map.of("sn", "X")), false));
        StepOutcome update = noRequests(server, () -> new LdapUpdateStep(directories).execute(Map.of(
                "dn", "cn=x,ou=users", "find", Map.of("uid", "x"), "attributes", Map.of("sn", "Y")), false));
        StepOutcome delete = noRequests(server, () -> new LdapDeleteStep(directories).execute(Map.of(
                "dn", "cn=x,ou=users", "find", Map.of("uid", "x")), false));
        for (StepOutcome outcome : List.of(verify, update, delete)) {
            assertThat(outcome.isFinal()).isTrue();
            assertThat(outcome.message()).contains("both 'dn' and 'find'");
        }
    }

    @Test
    @DisplayName("Neither dn: nor find: is refused before any I/O")
    void testNeitherDnNorFind() {
        StepOutcome outcome = noRequests(server, () -> new LdapVerifyStep(directories).execute(Map.of(
                "expect", Map.of("sn", "X")), false));
        assertThat(outcome.isFinal()).isTrue();
        assertThat(outcome.message()).contains("neither 'dn' nor 'find'");
        StepOutcome delete = noRequests(server, () -> new LdapDeleteStep(directories).execute(Map.of(), false));
        assertThat(delete.isFinal()).isTrue();
    }

    @Test
    @DisplayName("An empty find:, or a value that is not text, is refused before any I/O")
    void testFindEmptyMapOrNonStringValue() {
        LdapVerifyStep verify = new LdapVerifyStep(directories);
        StepOutcome empty = noRequests(server, () -> verify.execute(Map.of("find", Map.of(), "expect", Map.of("sn", "X")), false));
        StepOutcome notMap = noRequests(server, () -> verify.execute(Map.of("find", "uid=x", "expect", Map.of("sn", "X")), false));
        StepOutcome number = noRequests(server, () -> verify.execute(Map.of("find", Map.of("uid", 5), "expect", Map.of("sn", "X")), false));
        StepOutcome blank = noRequests(server, () -> verify.execute(Map.of("find", Map.of("uid", " "), "expect", Map.of("sn", "X")), false));
        assertThat(List.of(empty, notMap, number, blank)).allSatisfy(outcome -> assertThat(outcome.isFinal()).isTrue());
        assertThat(empty.message()).contains("'find' must be a map");
        assertThat(number.message()).contains("uid");
        assertThat(blank.message()).contains("uid");
    }

    @Test
    @DisplayName("ldap.update finds the entry by attribute")
    void testUpdateByFind() throws Exception {
        String dn = addPerson(server, "cn=find.update,ou=users", "uid: find-update-1");
        try {
            StepOutcome outcome = new LdapUpdateStep(directories).execute(Map.of(
                    "find", Map.of("uid", "find-update-1"), "attributes", Map.of("title", "Found")), true);
            assertThat(outcome.success()).as(outcome.message()).isTrue();
            assertThat(outcome.value()).isEqualTo(dn);
            assertThat(server.getServer().getEntry(dn + "," + BASE_DN).getAttributeValue("title")).isEqualTo("Found");
        } finally {
            remove(server, dn);
        }
    }

    @Test
    @DisplayName("ldap.delete finds the entry by attribute")
    void testDeleteByFind() {
        String dn = addPerson(server, "cn=find.delete,ou=users", "uid: find-delete-1");
        StepOutcome outcome = new LdapDeleteStep(directories).execute(Map.of("find", Map.of("uid", "find-delete-1")), true);
        assertThat(outcome.success()).as(outcome.message()).isTrue();
        assertThat(outcome.value()).isEqualTo(dn);
        assertThat(present(server, dn)).isFalse();
    }

    @Test
    @DisplayName("exists: false with find: passes when nothing matches; exists: true passes on one match")
    void testExistsFalseWithFindPassesWhenNoneMatch() {
        LdapVerifyStep verify = new LdapVerifyStep(directories);
        StepOutcome absent = verify.execute(Map.of("find", Map.of("uid", "find-gone"), "exists", false), false);
        assertThat(absent.success()).as(absent.message()).isTrue();
        String dn = addPerson(server, "cn=find.exists,ou=users", "uid: find-exists");
        try {
            StepOutcome present = verify.execute(Map.of("find", Map.of("uid", "find-exists"), "exists", true), false);
            assertThat(present.success()).as(present.message()).isTrue();
            StepOutcome notGone = verify.execute(Map.of("find", Map.of("uid", "find-exists"), "exists", false), false);
            assertThat(notGone.success()).isFalse();
        } finally {
            remove(server, dn);
        }
    }

    @Test
    @DisplayName("find: on a secret-named attribute never shows its value")
    void testFindOnSecretAttributeMasksValue() {
        StepOutcome outcome = new LdapVerifyStep(directories).execute(Map.of(
                "find", Map.of("secretAnswer", "Sekr3t-Find-77"), "expect", Map.of("sn", "X")), false);
        assertThat(outcome.success()).isFalse();
        assertThat(outcome.message()).doesNotContain("Sekr3t-Find-77").contains("secretAnswer=***");
        assertThat(((LdapEvidence) outcome.evidence()).find()).isEqualTo("secretAnswer=***");
    }

    @Test
    @DisplayName("Validation catches neither or both of dn/find, and an update or verify with nothing to do (ITF-33 review)")
    void testLiteralProblems() {
        LdapVerifyStep verify = new LdapVerifyStep(directories);
        LdapUpdateStep update = new LdapUpdateStep(directories);
        LdapDeleteStep delete = new LdapDeleteStep(directories);

        assertThat(delete.literalProblem(Map.of())).hasValueSatisfying(m -> assertThat(m.key()).isEqualTo("step.ldap.find.neither"));
        assertThat(delete.literalProblem(Map.of("dn", "a", "find", Map.of("uid", "a"))))
                .hasValueSatisfying(m -> assertThat(m.key()).isEqualTo("step.ldap.find.dnAndFind"));
        assertThat(update.literalProblem(Map.of("dn", "a")))
                .hasValueSatisfying(m -> assertThat(m.key()).isEqualTo("step.ldap.update.nothingToChange"));
        assertThat(verify.literalProblem(Map.of("find", Map.of("uid", "a"))))
                .hasValueSatisfying(m -> assertThat(m.key()).isEqualTo("step.ldap.verify.nothingToCheck"));

        assertThat(delete.literalProblem(Map.of("dn", "${x}"))).isEmpty();
        assertThat(update.literalProblem(Map.of("find", Map.of("uid", "a"), "enabled", false))).isEmpty();
        assertThat(verify.literalProblem(Map.of("dn", "a", "login", Map.of("password", "${p}")))).isEmpty();
    }

    @Test
    @DisplayName("A validation message never shows a secret-named find: value")
    void testLiteralProblemMasksSecretFind() {
        assertThat(new LdapUpdateStep(directories).literalProblem(Map.of("find", Map.of("secretAnswer", "Sekr3t-Find-88"))))
                .hasValueSatisfying(m -> assertThat(String.valueOf(m.args())).doesNotContain("Sekr3t-Find-88").contains("secretAnswer=***"));
    }
}
