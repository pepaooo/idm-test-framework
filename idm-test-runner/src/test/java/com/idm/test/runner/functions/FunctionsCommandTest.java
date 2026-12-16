package com.idm.test.runner.functions;

import com.idm.test.runner.CommandLine;
import com.idm.test.runner.ExitCodes;
import com.idm.test.runner.InitCommand;
import com.idm.test.runner.UsageException;
import com.idm.test.runner.functions.testjar.EmployeeIds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("idmtest functions")
class FunctionsCommandTest {

    private static final String SECRET = "fake-idgen-pw-8Rk";
    private static final String LITERAL_PASSWORD = "written-in-plain-3Jx";
    private static final String NAMING = "function loginName(a, b) { return a + b; }\n";

    @TempDir
    Path temp;

    private Path ws;
    private FunctionApprovals approvals;
    private ByteArrayOutputStream outBytes;

    @BeforeEach
    void setUp() throws Exception {
        ws = temp.resolve("ws");
        InitCommand.run(ws, new PrintStream(OutputStream.nullOutputStream()));
        Files.writeString(ws.resolve("functions/naming.js"), NAMING);
        Files.createDirectories(ws.resolve("functions/lib"));
        Files.writeString(ws.resolve("functions/lib/helper.js"), "function helper() {}\n");
        TestJars.jarOf(ws.resolve("functions/lib"), "employee-ids.jar", EmployeeIds.class);
        Files.writeString(ws.resolve("config/application-lab.yml"), """
                idm:
                  test:
                    functions:
                      java-classes: [java.util.*, java.time.*]
                      settings:
                        idgenUrl: https://idgen.example.test
                        idgenPassword: ${IDGEN_PASSWORD}
                        adminPassword: %s
                """.formatted(LITERAL_PASSWORD));
        Files.writeString(ws.resolve("secrets.env"), "IDGEN_PASSWORD=" + SECRET + "\n");
        approvals = new FunctionApprovals(temp.resolve("home/.idmtest/function-approvals.json"), Clock.systemUTC());
        outBytes = new ByteArrayOutputStream();
    }

    private int run(String input, String... args) {
        List<String> all = new ArrayList<>(List.of("functions"));
        all.addAll(List.of(args));
        all.addAll(List.of("--workspace", ws.toString()));
        return FunctionsCommand.run(CommandLine.parse(all.toArray(String[]::new)),
                new BufferedReader(new StringReader(input)), new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                new PrintStream(OutputStream.nullOutputStream()), approvals);
    }

    private String out() {
        return outBytes.toString(StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("Should list the files and JARs with sizes, the allow-list, the settings as written and the hash")
    void testList() throws Exception {
        int exit = run("", "--profile", "lab");

        assertThat(exit).isEqualTo(ExitCodes.OK);
        long jarSize = Files.size(ws.resolve("functions/lib/employee-ids.jar"));
        assertThat(out()).contains("Function library of profile 'lab'",
                "naming.js  (" + NAMING.length() + " bytes)",
                "lib/helper.js  (21 bytes)",
                "employee-ids.jar  (" + jarSize + " bytes)",
                "Java classes (idm.test.functions.java-classes): java.util.*, java.time.*",
                "idgenUrl: https://idgen.example.test",
                "idgenPassword: ${IDGEN_PASSWORD}",
                "adminPassword: ***",
                "(not approved)")
                .doesNotContain(SECRET).doesNotContain(LITERAL_PASSWORD).doesNotContain("README.md");
        assertThat(out()).containsPattern("hash: [0-9a-f]{64}");
        assertThat(approvals.file()).doesNotExist();
    }

    @Test
    @DisplayName("Should approve with --yes the hash it showed, then list it approved, and revoke it")
    void testApproveYesAndRevoke() {
        assertThat(run("", "approve", "--profile", "lab", "--yes")).isEqualTo(ExitCodes.OK);
        assertThat(out()).contains("approved the function library").doesNotContain("[y/N]");
        String hash = out().replaceAll("(?s).*hash: ([0-9a-f]{64}).*", "$1");
        assertThat(approvals.forWorkspace(ws, "lab").approved(hash)).isTrue();

        outBytes.reset();
        run("", "list", "--profile", "lab");
        assertThat(out()).contains("(approved on this machine)");

        outBytes.reset();
        run("", "revoke", "--profile", "lab");
        assertThat(out()).contains("revoked the approval of the function library");
        assertThat(approvals.forWorkspace(ws, "lab").approved(hash)).isFalse();
    }

    @Test
    @DisplayName("Should ask y/N, take no or the end of input as no, and need a new approval after a change")
    void testAskAndChange() throws Exception {
        run("n\n", "approve", "--profile", "lab");
        assertThat(out()).contains("[y/N]", "the function library is not approved");

        run("y\n", "approve", "--profile", "lab");
        assertThat(out()).contains("approved the function library");

        Files.writeString(ws.resolve("secrets.env"), "IDGEN_PASSWORD=another-secret-4Tp\n");
        outBytes.reset();
        run("", "list", "--profile", "lab");
        assertThat(out()).contains("(approved on this machine)");

        Files.writeString(ws.resolve("functions/naming.js"), NAMING + "function more() { return 1; }\n");
        outBytes.reset();
        run("", "approve", "--profile", "lab");
        assertThat(out()).contains("(not approved)", "the function library is not approved");
    }

    @Test
    @DisplayName("Should refuse a bad action, --yes outside approve, and a missing profile")
    void testUsage() {
        assertThatThrownBy(() -> run("", "approve-all", "--profile", "lab")).isInstanceOf(UsageException.class)
                .hasMessageContaining("list, approve or revoke");
        assertThatThrownBy(() -> run("", "list", "--profile", "lab", "--yes")).isInstanceOf(UsageException.class)
                .hasMessageContaining("--yes is only for idmtest functions approve");
        assertThatThrownBy(() -> run("", "list")).isInstanceOf(UsageException.class)
                .hasMessageContaining("--profile");
        assertThatThrownBy(() -> CommandLine.parse("functions", "list", "extra")).isInstanceOf(UsageException.class);
    }
}
