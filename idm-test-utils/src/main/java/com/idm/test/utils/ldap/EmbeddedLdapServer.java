package com.idm.test.utils.ldap;

import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.listener.InMemoryListenerConfig;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedAddRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedCompareRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedDeleteRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedExtendedRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedModifyDNRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedModifyRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedSASLBindRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedSearchRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedSimpleBindRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryOperationInterceptor;
import com.unboundid.ldap.sdk.Entry;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.schema.Schema;
import com.unboundid.ldif.LDIFException;
import com.unboundid.ldif.LDIFReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicLong;

/**
 * An UnboundID in-memory LDAP directory for tests.
 * <p>
 * Shared by {@code idm-connector-ldap} (fixed port, dc=springframework,dc=org) and
 * {@code idm-test-scenarios} (ephemeral port, dc=test,dc=com). Standard schema validation
 * is deliberately left enabled so that malformed entries fail here rather than surfacing
 * later against a real directory.
 * <p>
 * The server counts the requests it receives ({@link #requests()}, {@link #searches()}), so a test
 * can check what reached the directory without mocking the connector. UnboundID accepts an
 * interceptor only before the server starts, so counting is always on; read the counters as a
 * difference around the code under test.
 */
public final class EmbeddedLdapServer implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(EmbeddedLdapServer.class);

    private final InMemoryDirectoryServer server;
    private final int port;
    private final RequestCounter counter;

    private EmbeddedLdapServer(InMemoryDirectoryServer server, int port, RequestCounter counter) {
        this.server = server;
        this.port = port;
        this.counter = counter;
    }

    /**
     * Starts an in-memory directory.
     *
     * @param baseDn                root suffix, e.g. {@code dc=test,dc=com}
     * @param bindDn                DN accepted for authentication; need not exist as an entry
     * @param bindPassword          password for {@code bindDn}
     * @param port                  TCP port, or {@code 0} to bind an ephemeral port
     * @param ldifClasspathResource classpath LDIF to import after the base entry, or {@code null}
     * @return a started server; the caller owns it and must {@link #close()} it
     */
    public static EmbeddedLdapServer start(
            String baseDn,
            String bindDn,
            String bindPassword,
            int port,
            String ldifClasspathResource) throws LDAPException, LDIFException, IOException {

        return start(baseDn, bindDn, bindPassword, port, ldifClasspathResource, null);
    }

    /**
     * Starts an in-memory directory using a specific schema.
     *
     * @param schema schema to enforce, or {@code null} for the standard schema. Pass a
     *               custom schema to model attributes a real directory defines but the
     *               LDAP standard does not; passing {@code null} keeps validation on,
     *               and validation should never be disabled outright.
     * @see #start(String, String, String, int, String)
     */
    public static EmbeddedLdapServer start(
            String baseDn,
            String bindDn,
            String bindPassword,
            int port,
            String ldifClasspathResource,
            Schema schema) throws LDAPException, LDIFException, IOException {
        return start(baseDn, bindDn, bindPassword, port, ldifClasspathResource, schema,
                new InMemoryOperationInterceptor[0]);
    }

    /**
     * Starts an in-memory directory with a specific schema and extra interceptors, for tests that
     * need the directory to answer as a real one would where UnboundID does not (a password
     * policy refusal, say). The interceptors run after the request counter.
     *
     * @see #start(String, String, String, int, String, Schema)
     */
    public static EmbeddedLdapServer start(
            String baseDn,
            String bindDn,
            String bindPassword,
            int port,
            String ldifClasspathResource,
            Schema schema,
            InMemoryOperationInterceptor... interceptors) throws LDAPException, LDIFException, IOException {

        InMemoryDirectoryServerConfig config = new InMemoryDirectoryServerConfig(baseDn);
        if (schema != null) {
            config.setSchema(schema);
        }
        config.setListenerConfigs(InMemoryListenerConfig.createLDAPConfig("default", port));
        config.addAdditionalBindCredentials(bindDn, bindPassword);
        RequestCounter counter = new RequestCounter();
        config.addInMemoryOperationInterceptor(counter);
        for (InMemoryOperationInterceptor interceptor : interceptors) {
            config.addInMemoryOperationInterceptor(interceptor);
        }

        InMemoryDirectoryServer server = new InMemoryDirectoryServer(config);
        server.add(buildBaseEntry(baseDn));
        server.startListening();

        int boundPort = server.getListenPort();
        EmbeddedLdapServer embedded = new EmbeddedLdapServer(server, boundPort, counter);

        if (ldifClasspathResource != null) {
            embedded.importLdif(ldifClasspathResource);
        }

        log.info("Embedded LDAP server started on {} with base DN {}", embedded.getUrl(), baseDn);
        return embedded;
    }

    /**
     * Builds the root entry from the base DN's first RDN.
     * {@code dc=test,dc=com} yields a domain entry with {@code dc: test};
     * {@code o=example} yields an organization entry with {@code o: example}.
     */
    private static Entry buildBaseEntry(String baseDn) throws LDIFException {
        String firstRdn = baseDn.split(",")[0].trim();
        int separator = firstRdn.indexOf('=');
        String attribute = firstRdn.substring(0, separator).trim();
        String value = firstRdn.substring(separator + 1).trim();

        // Note: Entry has no (String dn, String... ldifLines) constructor. The varargs
        // constructor takes full LDIF lines, so the DN must be passed as "dn: ..." here.
        if ("dc".equalsIgnoreCase(attribute)) {
            return new Entry(
                    "dn: " + baseDn, "objectClass: top", "objectClass: domain", "dc: " + value);
        }
        if ("o".equalsIgnoreCase(attribute)) {
            return new Entry(
                    "dn: " + baseDn, "objectClass: top", "objectClass: organization", "o: " + value);
        }
        throw new IllegalArgumentException(
                "Unsupported base DN '" + baseDn + "': first RDN must use 'dc' or 'o'");
    }

    private void importLdif(String classpathResource) throws IOException {
        try (InputStream stream =
                     EmbeddedLdapServer.class.getClassLoader().getResourceAsStream(classpathResource)) {

            if (stream == null) {
                throw new IOException("LDIF resource not found on classpath: " + classpathResource);
            }

            try (LDIFReader reader = new LDIFReader(stream)) {
                Entry entry;
                int count = 0;
                while ((entry = reader.readEntry()) != null) {
                    server.add(entry);
                    count++;
                }
                log.info("Imported {} entries from {}", count, classpathResource);
            } catch (LDIFException | LDAPException e) {
                throw new IOException("Failed to import LDIF " + classpathResource, e);
            }
        }
    }

    public int getPort() {
        return port;
    }

    public String getUrl() {
        return "ldap://localhost:" + port;
    }

    /** Every request received since start, binds included: add, bind, compare, delete, extended, modify, modify DN, search. */
    public long requests() {
        return counter.requests.get();
    }

    /** Search requests received since start. */
    public long searches() {
        return counter.searches.get();
    }

    public InMemoryDirectoryServer getServer() {
        return server;
    }

    @Override
    public void close() {
        log.info("Stopping embedded LDAP server on port {}", port);
        server.shutDown(true);
    }

    /** Counts each request as it arrives; the requests themselves pass through unchanged. */
    private static final class RequestCounter extends InMemoryOperationInterceptor {

        private final AtomicLong requests = new AtomicLong();
        private final AtomicLong searches = new AtomicLong();

        @Override
        public void processAddRequest(InMemoryInterceptedAddRequest request) {
            requests.incrementAndGet();
        }

        @Override
        public void processSimpleBindRequest(InMemoryInterceptedSimpleBindRequest request) {
            requests.incrementAndGet();
        }

        @Override
        public void processSASLBindRequest(InMemoryInterceptedSASLBindRequest request) {
            requests.incrementAndGet();
        }

        @Override
        public void processCompareRequest(InMemoryInterceptedCompareRequest request) {
            requests.incrementAndGet();
        }

        @Override
        public void processDeleteRequest(InMemoryInterceptedDeleteRequest request) {
            requests.incrementAndGet();
        }

        @Override
        public void processExtendedRequest(InMemoryInterceptedExtendedRequest request) {
            requests.incrementAndGet();
        }

        @Override
        public void processModifyRequest(InMemoryInterceptedModifyRequest request) {
            requests.incrementAndGet();
        }

        @Override
        public void processModifyDNRequest(InMemoryInterceptedModifyDNRequest request) {
            requests.incrementAndGet();
        }

        @Override
        public void processSearchRequest(InMemoryInterceptedSearchRequest request) {
            requests.incrementAndGet();
            searches.incrementAndGet();
        }
    }
}
