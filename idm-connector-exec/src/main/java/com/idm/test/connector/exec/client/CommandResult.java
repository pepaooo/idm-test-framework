package com.idm.test.connector.exec.client;

import java.util.List;

/**
 * What a command did.
 *
 * @param exitCode       its exit code; {@code -1} when it timed out or was stopped
 * @param stdout         the first {@code max-output} bytes of stdout, decoded
 * @param stderr         the first {@code max-output} bytes of stderr, decoded
 * @param stdoutBytes    every byte it wrote to stdout, kept or not
 * @param stderrBytes    every byte it wrote to stderr, kept or not
 * @param durationMillis from start to end
 * @param timedOut       whether it was stopped at its timeout, or because the run was stopped
 * @param argv           the executable and arguments it was started with, secrets included: mask before
 *                       showing; for a command on a host the list, not the remote command string
 * @param host           the host it ran on ({@code idm.test.hosts} name), or {@code null} when it ran here
 * @param stopped        whether it was ended because the run was stopped
 * @param mayStillRun    on a host: it was ended locally, but ending the remote process could not be confirmed,
 *                       so it may keep running until its own timeout
 */
public record CommandResult(int exitCode, String stdout, String stderr, long stdoutBytes, long stderrBytes,
                            long durationMillis, boolean timedOut, List<String> argv, String host, boolean stopped,
                            boolean mayStillRun) {

    public CommandResult {
        argv = List.copyOf(argv);
    }
}
