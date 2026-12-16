package com.idm.test.runner.functions;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@DisplayName("Function approvals")
class FunctionApprovalsTest {

    private static final String HASH = "a".repeat(64);
    private static final String OTHER_HASH = "b".repeat(64);

    @TempDir
    Path temp;

    private Path ws;
    private FunctionApprovals approvals;

    @BeforeEach
    void setUp() throws IOException {
        ws = Files.createDirectories(temp.resolve("ws"));
        approvals = new FunctionApprovals(temp.resolve("home/.idmtest/function-approvals.json"), Clock.systemUTC());
    }

    @Test
    @DisplayName("Should approve exactly the hash, for this workspace and profile, until revoked")
    void testApproveAndRevoke() {
        assertThat(approvals.forWorkspace(ws, "lab").approved(HASH)).isFalse();

        approvals.approve(ws, "lab", HASH);

        assertThat(approvals.forWorkspace(ws, "lab").approved(HASH)).isTrue();
        assertThat(approvals.forWorkspace(ws, "lab").approved(OTHER_HASH)).isFalse();
        assertThat(approvals.file()).isRegularFile();

        approvals.revoke(ws, "lab");
        assertThat(approvals.forWorkspace(ws, "lab").approved(HASH)).isFalse();
    }

    @Test
    @DisplayName("Should not approve another profile or another workspace")
    void testOtherProfileAndWorkspace() throws IOException {
        Path other = Files.createDirectories(temp.resolve("other"));
        approvals.approve(ws, "lab", HASH);

        assertThat(approvals.forWorkspace(ws, "prod").approved(HASH)).isFalse();
        assertThat(approvals.forWorkspace(other, "lab").approved(HASH)).isFalse();
    }

    @Test
    @DisplayName("Should approve the folder a link points to, so a link moved to another workspace is not approved")
    void testSymlinkedWorkspace() throws IOException {
        Path other = Files.createDirectories(temp.resolve("other"));
        Path link = temp.resolve("link");
        try {
            Files.createSymbolicLink(link, ws);
        } catch (IOException | UnsupportedOperationException e) {
            assumeTrue(false, "symbolic links not supported here");
        }
        approvals.approve(link, "lab", HASH);
        assertThat(approvals.forWorkspace(ws, "lab").approved(HASH)).isTrue();

        Files.delete(link);
        Files.createSymbolicLink(link, other);

        assertThat(approvals.forWorkspace(link, "lab").approved(HASH)).isFalse();
        assertThat(approvals.forWorkspace(other, "lab").approved(HASH)).isFalse();
    }

    @Test
    @DisplayName("Should read a corrupt file as nothing approved")
    void testCorruptFile() throws IOException {
        approvals.approve(ws, "lab", HASH);
        Files.writeString(approvals.file(), "{\"approvals\": [{\"workspace\": " + Files.readString(approvals.file()));

        assertThat(approvals.forWorkspace(ws, "lab").approved(HASH)).isFalse();
    }

    @Test
    @DisplayName("Should keep its approvals in ~/.idmtest/function-approvals.json, apart from the commands'")
    void testInUserHome() {
        assertThat(FunctionApprovals.inUserHome().file())
                .isEqualTo(Path.of(System.getProperty("user.home"), ".idmtest", "function-approvals.json"));
    }
}
