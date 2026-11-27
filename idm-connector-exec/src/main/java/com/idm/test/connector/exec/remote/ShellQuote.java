package com.idm.test.connector.exec.remote;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Quotes arguments for POSIX {@code sh}: each in single quotes, inside which nothing is special, with a
 * {@code '} written as {@code '\''} (close, an escaped quote, reopen). A value quoted this way is exactly
 * one word and never syntax. Whether the remote login shell really is POSIX is proven per host by
 * {@link RemoteRunner}'s quoting check.
 */
public final class ShellQuote {

    private ShellQuote() {
    }

    /** @return {@code argv} quoted and joined by single spaces */
    public static String posix(List<String> argv) {
        return argv.stream().map(ShellQuote::quote).collect(Collectors.joining(" "));
    }

    /** @return {@code arg} as one single-quoted word */
    public static String quote(String arg) {
        return "'" + arg.replace("'", "'\\''") + "'";
    }
}
