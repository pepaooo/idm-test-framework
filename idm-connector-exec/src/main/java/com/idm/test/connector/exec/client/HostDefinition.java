package com.idm.test.connector.exec.client;

import java.time.Duration;

/**
 * A host registered commands can run on ({@code idm.test.hosts.<name>}, ADR 0009). Either as a run uses it
 * (credentials resolved) or as written in the settings ({@code ${NAME}} kept), which is what approvals hash.
 *
 * @param address              DNS name or IP
 * @param port                 {@code null} for 22
 * @param user                 the login user
 * @param hostKey              the pinned public key, as {@code ssh-keyscan} prints it
 * @param password             a {@code ${NAME}} as written; or {@code null} when a key file is used
 * @param privateKeyFile       a path to an OpenSSH or PEM private key; or {@code null} with a password
 * @param privateKeyPassphrase a {@code ${NAME}} as written, or {@code null}
 * @param connectTimeout       {@code null} for 10 seconds; bounds the connection and the login
 */
public record HostDefinition(String address, Integer port, String user, String hostKey, String password,
                             String privateKeyFile, String privateKeyPassphrase, Duration connectTimeout) {

    public static final int DEFAULT_PORT = 22;
    public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(10);

    public HostDefinition {
        port = port == null ? DEFAULT_PORT : port;
        connectTimeout = connectTimeout == null ? DEFAULT_CONNECT_TIMEOUT : connectTimeout;
        password = blankToNull(password);
        privateKeyFile = blankToNull(privateKeyFile);
        privateKeyPassphrase = blankToNull(privateKeyPassphrase);
    }

    /** Never shows the credentials. */
    @Override
    public String toString() {
        return "HostDefinition[address=" + address + ", port=" + port + ", user=" + user + ", credential="
                + (password != null ? "password" : privateKeyFile != null ? "private key" : "none") + "]";
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
