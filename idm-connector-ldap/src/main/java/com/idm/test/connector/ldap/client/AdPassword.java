package com.idm.test.connector.ldap.client;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * Active Directory's password attribute, {@code unicodePwd}: the password in double quotes,
 * encoded UTF-16LE, with no escaping of quotes inside it. AD accepts it only over an encrypted
 * connection and never returns it. Nothing here ever puts the password in a message.
 */
public final class AdPassword {

    /** The attribute AD keeps passwords in. */
    public static final String ATTRIBUTE = "unicodePwd";

    /** The code AD prefixes to a password its policy refuses. */
    static final String POLICY_CODE = "0000052D";

    private static final String MASK = "****";

    private AdPassword() {
    }

    public static byte[] encode(String password) {
        return ("\"" + password + "\"").getBytes(StandardCharsets.UTF_16LE);
    }

    /**
     * AD's reason when its password policy refused the request ({@code 0000052D: …}), with the
     * password replaced wherever it appears; empty for any other failure.
     */
    static Optional<String> refusalReason(String message, String password) {
        if (message == null) {
            return Optional.empty();
        }
        // Masked before anything is cut: a password holding ']' must not end the reason inside itself.
        message = scrub(message, password);
        int code = message.indexOf(POLICY_CODE);
        if (code < 0) {
            return Optional.empty();
        }
        String reason = message.substring(code + POLICY_CODE.length());
        if (reason.startsWith(":")) {
            reason = reason.substring(1);
        }
        int end = reason.indexOf(']');
        if (end >= 0) {
            reason = reason.substring(0, end);
        }
        return Optional.of(reason.trim());
    }

    /** {@code text} with every occurrence of {@code password} replaced. */
    static String scrub(String text, String password) {
        if (text == null || password == null || password.isEmpty()) {
            return text;
        }
        return text.replace(password, MASK);
    }
}
