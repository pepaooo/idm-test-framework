package com.idm.test.connector.exec.remote;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class RemoteOutputTest {

    private static void write(RemoteOutput out, String... pieces) {
        for (String piece : pieces) {
            byte[] bytes = piece.getBytes(StandardCharsets.UTF_8);
            out.write(bytes, 0, bytes.length);
        }
    }

    @Test
    void testPidLineStrippedAcrossChunks() {
        RemoteOutput out = RemoteOutput.withPidLine(1024);
        write(out, "idm", "test-pid:12", "3\nhel", "lo");
        assertThat(out.pid()).hasValue(123);
        assertThat(new String(out.kept(), StandardCharsets.UTF_8)).isEqualTo("hello");
        assertThat(out.total()).isEqualTo(5);
        assertThat(out.malformed()).isFalse();
    }

    @Test
    void testPidLineAndOutputInOneWrite() {
        RemoteOutput out = RemoteOutput.withPidLine(3);
        write(out, "idmtest-pid:7\nhello");
        assertThat(out.pid()).hasValue(7);
        assertThat(new String(out.kept(), StandardCharsets.UTF_8)).isEqualTo("hel");
        assertThat(out.total()).isEqualTo(5);
    }

    @Test
    void testMalformedFirstLine() {
        RemoteOutput out = RemoteOutput.withPidLine(1024);
        write(out, "garbage\nmore");
        assertThat(out.malformed()).isTrue();
        assertThat(out.pid()).isEmpty();
        assertThat(out.kept()).isEmpty();

        RemoteOutput letters = RemoteOutput.withPidLine(1024);
        write(letters, "idmtest-pid:12a\n");
        assertThat(letters.malformed()).isTrue();
    }

    @Test
    void testNoNewlineWithin64Bytes() {
        RemoteOutput out = RemoteOutput.withPidLine(1024);
        write(out, "x".repeat(65));
        assertThat(out.malformed()).isTrue();
    }

    @Test
    void testPlainKeepsEverything() {
        RemoteOutput out = RemoteOutput.plain(1024);
        write(out, "idmtest-pid:1\nx");
        assertThat(new String(out.kept(), StandardCharsets.UTF_8)).isEqualTo("idmtest-pid:1\nx");
        assertThat(out.pid()).isEmpty();
    }
}
