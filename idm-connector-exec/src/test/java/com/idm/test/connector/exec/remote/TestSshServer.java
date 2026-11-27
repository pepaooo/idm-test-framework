package com.idm.test.connector.exec.remote;

import com.idm.test.connector.exec.client.HostDefinition;
import com.idm.test.connector.exec.client.RegisteredHost;
import com.idm.test.utils.ssh.EmbeddedSshServer;

import java.io.IOException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.time.Duration;
import java.util.Optional;

/** {@link EmbeddedSshServer} with the hosts these tests register for it. */
final class TestSshServer implements AutoCloseable {

    static final String USER = EmbeddedSshServer.USER;
    static final String PASSWORD = EmbeddedSshServer.PASSWORD;
    static final String PASSPHRASE = EmbeddedSshServer.PASSPHRASE;

    enum Mode { NORMAL, NO_TIMEOUT_LIMIT, NO_TIMEOUT, CSH }

    private final EmbeddedSshServer server;

    TestSshServer() throws Exception {
        this(Mode.NORMAL);
    }

    TestSshServer(Mode mode) throws Exception {
        server = new EmbeddedSshServer(EmbeddedSshServer.Mode.valueOf(mode.name()));
    }

    TestSshServer(String clientKeyType) throws Exception {
        server = new EmbeddedSshServer(EmbeddedSshServer.Mode.NORMAL, clientKeyType);
    }

    int openSessions() { return server.openSessions(); }

    int port() { return server.port(); }
    String hostKeyLine() { return server.hostKeyLine(); }
    KeyPair clientKey() { return server.clientKey(); }
    int connections() { return server.connections(); }
    int commands() { return server.commands(); }
    Path dir() { return server.dir(); }

    Path clientKeyFile(String passphrase) throws IOException, GeneralSecurityException {
        return server.clientKeyFile(passphrase);
    }

    /** A host for this server, logging in with the password. */
    RegisteredHost host() {
        return host(hostKeyLine(), PASSWORD);
    }

    RegisteredHost host(String pinnedKey, String password) {
        HostDefinition resolved = new HostDefinition("127.0.0.1", port(), USER, pinnedKey, password, null, null,
                Duration.ofSeconds(5));
        HostDefinition written = new HostDefinition("127.0.0.1", port(), USER, pinnedKey, "${IDM_SSH_PASSWORD}", null,
                null, Duration.ofSeconds(5));
        return RegisteredHost.of("lab", resolved, written, Optional.empty());
    }

    /** A host for this server, logging in with the client key in {@code keyFile}. */
    RegisteredHost keyHost(Path keyFile, String passphrase) {
        HostDefinition resolved = new HostDefinition("127.0.0.1", port(), USER, hostKeyLine(), null,
                keyFile.toString(), passphrase, Duration.ofSeconds(5));
        HostDefinition written = new HostDefinition("127.0.0.1", port(), USER, hostKeyLine(), null,
                keyFile.toString(), passphrase == null ? null : "${KEY_PASS}", Duration.ofSeconds(5));
        return RegisteredHost.of("lab", resolved, written, Optional.empty());
    }

    static void deleteQuietly(Path dir) {
        EmbeddedSshServer.deleteQuietly(dir);
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
