package com.idm.test.runner.ui.api;

import com.idm.test.runner.InitCommand;
import com.idm.test.runner.Workspace;
import com.idm.test.runner.functions.FunctionApprovals;
import com.idm.test.runner.functions.FunctionsCommand;
import com.idm.test.runner.functions.LibraryHash;
import com.idm.test.runner.functions.TestJars;
import com.idm.test.runner.functions.testjar.EmployeeIds;
import com.idm.test.runner.ui.UiCommand;
import com.idm.test.runner.ui.UiHttp;
import com.idm.test.runner.ui.UiHttp.Response;
import com.idm.test.runner.ui.UiServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The workbench's Functions panel API over HTTP, against a running workbench. Every credential here is fake. */
@DisplayName("Workbench functions API")
class FunctionsControllerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SECRET = "fake-idgen-pw-8Rk";
    private static final String LITERAL_PASSWORD = "written-in-plain-3Jx";
    private static final String NAMING = "function loginName(a, b) { return a + b; }\n";

    @TempDir
    static Path home;
    private static String realHome;
    private static UiServer server;

    @TempDir
    Path temp;
    private Path ws;

    @BeforeAll
    static void start() {
        realHome = System.getProperty("user.home");
        System.setProperty("user.home", home.toString());
        server = UiCommand.start(0, Locale.ENGLISH, null, Map.of());
    }

    @AfterAll
    static void stop() throws Exception {
        if (server != null) {
            server.close();
        }
        System.setProperty("user.home", realHome);
    }

    @BeforeEach
    void openWorkspace() throws IOException {
        ws = temp.resolve("ws");
        InitCommand.run(ws, new PrintStream(OutputStream.nullOutputStream()));
        Files.writeString(ws.resolve("functions/naming.js"), NAMING);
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
        Response opened = UiHttp.send(server, "POST", "/api/workspaces/open",
                JSON.writeValueAsString(Map.of("path", ws.toString())));
        assertThat(opened.status()).as(opened.body()).isEqualTo(200);
    }

    /** Approvals live in the shared home: each test starts without any. */
    @AfterEach
    void forgetApprovals() throws IOException {
        Files.deleteIfExists(home.resolve(".idmtest/function-approvals.json"));
    }

    private static Response approve(String hash) throws IOException {
        return UiHttp.send(server, "POST", "/api/functions/approve?profile=lab",
                JSON.writeValueAsString(Map.of("hash", hash)));
    }

    @Test
    @DisplayName("GET lists the files and JARs with sizes, the allow-list, the settings as written and the run's hash")
    void testList() throws Exception {
        Response response = UiHttp.get(server, "/api/functions?profile=lab");

        assertThat(response.status()).as(response.body()).isEqualTo(200);
        JsonNode view = JSON.readTree(response.body());
        assertThat(view.get("files").toString())
                .isEqualTo("[{\"name\":\"naming.js\",\"size\":" + NAMING.length() + "}]");
        assertThat(view.get("jars").toString()).isEqualTo("[{\"name\":\"employee-ids.jar\",\"size\":"
                + Files.size(ws.resolve("functions/lib/employee-ids.jar")) + "}]");
        assertThat(view.get("javaClasses").toString()).isEqualTo("[\"java.util.*\",\"java.time.*\"]");
        assertThat(view.get("settings").get("idgenUrl").asString()).isEqualTo("https://idgen.example.test");
        assertThat(view.get("settings").get("idgenPassword").asString()).isEqualTo("${IDGEN_PASSWORD}");
        assertThat(view.get("settings").get("adminPassword").asString()).isEqualTo("***");
        Workspace workspace = new Workspace(ws);
        assertThat(view.get("hash").asString())
                .isEqualTo(LibraryHash.of(ws.resolve("functions"), FunctionsCommand.settings(workspace, "lab")));
        assertThat(view.get("approved").asBoolean()).isFalse();
        assertThat(view.get("abandoned").isNull()).isTrue();
        assertThat(response.body()).doesNotContain(SECRET).doesNotContain(LITERAL_PASSWORD);
    }

    @Test
    @DisplayName("Approve takes only the hash the panel showed: an old hash is 409 and approves nothing")
    void testApproveOnlyTheCurrentHash() throws Exception {
        Path approvals = home.resolve(".idmtest/function-approvals.json");
        String hash = JSON.readTree(UiHttp.get(server, "/api/functions?profile=lab").body()).get("hash").asString();

        Response stale = approve("0".repeat(64));
        assertThat(stale.status()).as(stale.body()).isEqualTo(409);
        assertThat(JSON.readTree(stale.body()).get("key").asString()).isEqualTo("ui.functions.changed");
        assertThat(approvals).doesNotExist();

        Response approved = approve(hash);
        assertThat(approved.status()).as(approved.body()).isEqualTo(200);
        JsonNode view = JSON.readTree(approved.body());
        assertThat(view.get("approved").asBoolean()).isTrue();
        assertThat(view.get("hash").asString()).isEqualTo(hash);
        assertThat(approved.body()).doesNotContain(SECRET).doesNotContain(LITERAL_PASSWORD);
        assertThat(FunctionApprovals.inUserHome().forWorkspace(ws, "lab").approved(hash)).isTrue();
        assertThat(Files.readString(approvals)).doesNotContain(SECRET);

        // a changed library is a new hash, not approved; the old one is stale
        Files.writeString(ws.resolve("functions/naming.js"), NAMING + "function more() { return 1; }\n");
        JsonNode changed = JSON.readTree(UiHttp.get(server, "/api/functions?profile=lab").body());
        assertThat(changed.get("approved").asBoolean()).isFalse();
        assertThat(changed.get("hash").asString()).isNotEqualTo(hash);
        assertThat(approve(hash).status()).isEqualTo(409);
    }

    @Test
    @DisplayName("Both endpoints are for the page's workspace: without the workspace header they are refused")
    void testNeedsWorkspaceHeader() throws Exception {
        Response get = UiHttp.request("GET", "/api/functions?profile=lab", "127.0.0.1:" + server.port(),
                Map.of("Cookie", UiHttp.cookie(server)), null, server.port());
        assertThat(get.status()).isEqualTo(409);
        assertThat(JSON.readTree(get.body()).get("key").asString()).isEqualTo("ui.workspace.missing");
        Response post = UiHttp.request("POST", "/api/functions/approve?profile=lab", "127.0.0.1:" + server.port(),
                Map.of("Cookie", UiHttp.cookie(server)), "{\"hash\":\"x\"}", server.port());
        assertThat(post.status()).isEqualTo(409);
        assertThat(home.resolve(".idmtest/function-approvals.json")).doesNotExist();
    }

    @Test
    @DisplayName("A bad profile name is refused")
    void testBadProfile() throws Exception {
        Response response = UiHttp.get(server, "/api/functions?profile=..%2Fx");
        assertThat(response.status()).isEqualTo(400);
    }
}
