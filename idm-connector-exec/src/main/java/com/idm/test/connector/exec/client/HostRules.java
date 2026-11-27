package com.idm.test.connector.exec.client;

import com.idm.test.connector.exec.client.CommandProblem.Kind;
import com.idm.test.connector.exec.remote.HostKey;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The rules a host's settings must follow before anything connects (ADR 0009). A reason names the
 * setting, never its value.
 */
public final class HostRules {

    /** Host names, like lab system names. */
    public static final Pattern NAME = Pattern.compile("[A-Za-z0-9_-]+");
    /** Exactly one {@code ${NAME}}, with no default: a default would be a literal in committed settings. */
    private static final Pattern REFERENCE = Pattern.compile("\\$\\{[A-Za-z_][A-Za-z0-9_.-]*}");

    private HostRules() {
    }

    public static Optional<CommandProblem> check(String name, HostDefinition asWritten, HostDefinition resolved) {
        if (name == null || !NAME.matcher(name).matches()) {
            return bad(name, "a host name is letters, digits, '-' and '_'");
        }
        if (blank(asWritten.address())) {
            return bad(name, "address is required");
        }
        if (blank(asWritten.user())) {
            return bad(name, "user is required");
        }
        if (blank(asWritten.hostKey())) {
            return bad(name, "host-key is required (the server's public key, as ssh-keyscan prints it)");
        }
        try {
            HostKey.parse(asWritten.hostKey());
        } catch (IllegalArgumentException e) {
            return bad(name, e.getMessage());
        }
        if (asWritten.port() < 1 || asWritten.port() > 65535) {
            return bad(name, "port must be 1 to 65535");
        }
        if (asWritten.connectTimeout().isNegative() || asWritten.connectTimeout().isZero()) {
            return bad(name, "connect-timeout must be positive");
        }
        boolean password = asWritten.password() != null;
        boolean key = asWritten.privateKeyFile() != null;
        if (password == key) {
            return bad(name, "set exactly one of password and private-key-file");
        }
        if (password && !REFERENCE.matcher(asWritten.password()).matches()) {
            return bad(name, "password must be one ${NAME} reference to secrets.env, never a value");
        }
        if (asWritten.privateKeyPassphrase() != null && !REFERENCE.matcher(asWritten.privateKeyPassphrase()).matches()) {
            return bad(name, "private-key-passphrase must be one ${NAME} reference to secrets.env, never a value");
        }
        if (password && asWritten.privateKeyPassphrase() != null) {
            return bad(name, "private-key-passphrase goes with private-key-file, not password");
        }
        String file = resolved.privateKeyFile() != null ? resolved.privateKeyFile() : asWritten.privateKeyFile();
        if (key && file.toLowerCase(Locale.ROOT).endsWith(".ppk")) {
            return bad(name, "private-key-file is a PuTTY key; convert it with puttygen " + file
                    + " -O private-openssh -o <new file>");
        }
        return Optional.empty();
    }

    private static Optional<CommandProblem> bad(String name, String reason) {
        return Optional.of(CommandProblem.of(Kind.BAD_HOST, String.valueOf(name), reason));
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
