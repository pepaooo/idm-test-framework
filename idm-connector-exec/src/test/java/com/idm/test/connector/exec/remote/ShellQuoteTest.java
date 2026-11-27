package com.idm.test.connector.exec.remote;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ShellQuoteTest {

    /** Every character POSIX sh treats specially outside single quotes, and the edge cases. */
    static final List<String> SPECIAL = List.of(" ", "'", "\"", "$", "`", "\\", "!", ";", "|", "&", "*", "?", "~",
            "#", "\n", "\t", "-n", "", "a'b'c", "$(id)", "`id`", "${HOME}", "'; rm -rf / #");

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void testQuotesEverySpecialCharacter() throws Exception {
        for (String value : SPECIAL) {
            String quoted = ShellQuote.quote(value);
            assertThat(quoted).as(value).startsWith("'").endsWith("'");
            assertThat(sh("printf '%s' " + quoted)).as(value).isEqualTo(value);
        }
    }

    @Test
    void testQuoteOfApostrophe() {
        assertThat(ShellQuote.quote("a'b")).isEqualTo("'a'\\''b'");
    }

    @Test
    void testPosixJoins() {
        assertThat(ShellQuote.posix(List.of("/bin/echo", "a b"))).isEqualTo("'/bin/echo' 'a b'");
    }

    private static String sh(String script) throws IOException, InterruptedException {
        Process process = new ProcessBuilder("/bin/sh", "-c", script).redirectErrorStream(true).start();
        process.getOutputStream().close();
        String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        process.waitFor();
        return out;
    }
}
