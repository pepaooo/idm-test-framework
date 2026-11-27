package com.idm.test.connector.exec.client;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The SHA-256 of a definition as written: what an approval holds. Every field counts, in a fixed order;
 * maps count by sorted key, so their order in the settings does not; each text is length-prefixed, so
 * {@code ["ab"]} and {@code ["a", "b"]} differ. Taken over the definition as written, so a {@code ${NAME}}
 * counts by its name and rotating a secret needs no new approval.
 */
public final class DefinitionHash {

    private DefinitionHash() {
    }

    /** {@code idmtest-command-v1}, for a command that runs here; unchanged by ADR 0009. */
    public static String of(CommandDefinition definition) {
        if (definition.host() != null) {
            throw new IllegalArgumentException("a remote definition is hashed with its host");
        }
        StringBuilder text = new StringBuilder("idmtest-command-v1\n");
        fields(text, definition);
        return sha256(text);
    }

    /**
     * {@code idmtest-command-v2}, for a command on a host (ADR 0009): every v1 field, then the host's name and
     * its settings as written ({@link #host}), so a changed host needs a new approval.
     *
     * @param host the host as written, or {@code null} when it is not declared
     */
    public static String of(CommandDefinition definition, String hostName, HostDefinition host) {
        StringBuilder text = new StringBuilder("idmtest-command-v2\n");
        fields(text, definition);
        if (host == null) {
            field(text, "host", hostName);
            field(text, "undeclared", "-");
        } else {
            host(text, hostName, host);
        }
        return sha256(text);
    }

    private static void fields(StringBuilder text, CommandDefinition definition) {
        field(text, "executable", definition.executable());
        list(text, "args", definition.args());
        map(text, "params", definition.params());
        map(text, "env", definition.env());
        field(text, "working-dir", definition.workingDir());
        field(text, "timeout", definition.timeout().toString());
        field(text, "max-output", Long.toString(definition.maxOutput()));
        list(text, "exit-codes", definition.exitCodes().stream().map(String::valueOf).toList());
        field(text, "encoding", definition.encoding());
    }

    /** The host fields as written, in a fixed order; credentials by their reference, never a value. */
    static void host(StringBuilder text, String name, HostDefinition host) {
        field(text, "host", name);
        field(text, "address", host.address());
        field(text, "port", String.valueOf(host.port()));
        field(text, "user", host.user());
        field(text, "host-key", normalizedKey(host.hostKey()));
        field(text, "connect-timeout", host.connectTimeout().toString());
        if (host.password() != null) {
            field(text, "credential", "password");
            field(text, "password", host.password());
        } else {
            field(text, "credential", "private-key");
            field(text, "private-key-file", host.privateKeyFile());
            field(text, "private-key-passphrase", host.privateKeyPassphrase());
        }
    }

    /** {@code <type> <base64>}: whitespace and the comment do not count. */
    private static String normalizedKey(String hostKey) {
        if (hostKey == null) {
            return null;
        }
        String[] parts = hostKey.strip().split("\\s+");
        return parts.length >= 2 ? parts[0] + " " + parts[1] : hostKey.strip();
    }

    static String sha256(StringBuilder text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }

    private static void field(StringBuilder text, String name, String value) {
        text.append(name).append('=');
        if (value == null) {
            text.append("-\n");
        } else {
            text.append(value.length()).append(':').append(value).append('\n');
        }
    }

    private static void list(StringBuilder text, String name, List<String> values) {
        text.append(name).append('[').append(values.size()).append("]\n");
        values.forEach(value -> field(text, " ", value));
    }

    private static void map(StringBuilder text, String name, Map<String, String> values) {
        text.append(name).append('{').append(values.size()).append("}\n");
        new TreeMap<>(values).forEach((key, value) -> {
            field(text, " key", key);
            field(text, " value", value);
        });
    }
}
