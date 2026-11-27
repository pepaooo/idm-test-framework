package com.idm.test.connector.exec.remote;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.OptionalLong;
import java.util.regex.Pattern;

/**
 * One output stream of a remote command, written by the SSH client as it arrives: keeps the first
 * {@code limit} bytes and counts them all. On stdout the first line is the {@code idmtest-pid:<digits>} the
 * remote command string prints before the command starts; it is taken off before anything is kept or
 * counted, however the bytes are split. A first line that is not that (or no newline within 64 bytes) is
 * {@link #malformed()}: the login shell did not run the string as written.
 */
final class RemoteOutput extends OutputStream {

    static final String PID_PREFIX = "idmtest-pid:";
    private static final Pattern PID_LINE = Pattern.compile("idmtest-pid:([0-9]{1,10})");
    private static final int MAX_PID_LINE = 64;

    private final long limit;
    private final ByteArrayOutputStream kept = new ByteArrayOutputStream();
    private final ByteArrayOutputStream firstLine = new ByteArrayOutputStream();
    private boolean awaitingPid;
    private boolean malformed;
    private long pid = -1;
    private long total;

    private RemoteOutput(long limit, boolean pidLine) {
        this.limit = limit;
        this.awaitingPid = pidLine;
    }

    /** stdout: the PID line first. */
    static RemoteOutput withPidLine(long limit) {
        return new RemoteOutput(limit, true);
    }

    /** stderr, or a command without a PID line. */
    static RemoteOutput plain(long limit) {
        return new RemoteOutput(limit, false);
    }

    @Override
    public synchronized void write(int b) {
        write(new byte[]{(byte) b}, 0, 1);
    }

    @Override
    public synchronized void write(byte[] bytes, int offset, int length) {
        int start = offset;
        int end = offset + length;
        while (awaitingPid && !malformed && start < end) {
            byte b = bytes[start++];
            if (b == '\n') {
                String line = firstLine.toString(StandardCharsets.US_ASCII);
                var matcher = PID_LINE.matcher(line);
                if (matcher.matches()) {
                    pid = Long.parseLong(matcher.group(1));
                    awaitingPid = false;
                } else {
                    malformed = true;
                }
            } else if (firstLine.size() >= MAX_PID_LINE) {
                malformed = true;
            } else {
                firstLine.write(b);
            }
        }
        if (awaitingPid || malformed) {
            return;
        }
        int n = end - start;
        long room = limit - kept.size();
        if (room > 0) {
            kept.write(bytes, start, (int) Math.min(room, n));
        }
        total += n;
    }

    /** @return the remote PID, once its line has arrived */
    synchronized OptionalLong pid() {
        return pid < 0 ? OptionalLong.empty() : OptionalLong.of(pid);
    }

    synchronized boolean malformed() {
        return malformed;
    }

    synchronized byte[] kept() {
        return kept.toByteArray();
    }

    synchronized long total() {
        return total;
    }
}
