package com.idm.test.runner.ui.api;

import com.idm.test.runner.InitCommand;
import com.idm.test.runner.SecretsEnv;
import com.idm.test.runner.ui.PlainSecretLint;
import com.idm.test.runner.ui.UiCommand;
import com.idm.test.runner.ui.UiHttp;
import com.idm.test.runner.ui.UiHttp.Response;
import com.idm.test.runner.ui.UiServer;
import com.idm.test.runner.ui.lab.ProfileYamlEditor;
import com.idm.test.utils.ldap.EmbeddedLdapServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** The lab settings API over HTTP, against a running workbench. Every credential here is fake. */
@DisplayName("Workbench lab settings API")
class LabControllerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String BASE_DN = "dc=test,dc=com";
    private static final String BIND_DN = "cn=admin,dc=test,dc=com";
    private static final String BIND_PASSWORD = "fake-bind-password-1";
    private static final String ENV_PASSWORD = "fake-env-password-2";

    @TempDir
    static Path home;
    private static String realHome;
    /** A workbench whose process environment sets nothing for the lab. */
    private static UiServer server;
    /** A workbench whose process environment sets the LDAP URL and password. */
    private static UiServer envServer;
    private static EmbeddedLdapServer ldap;

    @TempDir
    Path temp;

    @BeforeAll
    static void start() throws Exception {
        realHome = System.getProperty("user.home");
        System.setProperty("user.home", home.toString());
        server = UiCommand.start(0, Locale.ENGLISH, null, Map.of());
        envServer = UiCommand.start(0, Locale.ENGLISH, null,
                Map.of("IDM_TEST_LDAP_URL", "ldap://env-directory.test:389", "IDM_TEST_LDAP_PASSWORD", ENV_PASSWORD));
        ldap = EmbeddedLdapServer.start(BASE_DN, BIND_DN, BIND_PASSWORD, 0, null);
    }

    @AfterAll
    static void stop() throws Exception {
        if (server != null) {
            server.close();
        }
        if (envServer != null) {
            envServer.close();
        }
        if (ldap != null) {
            ldap.close();
        }
        System.setProperty("user.home", realHome);
    }

    /** Approvals live in the shared home: each test starts without any. */
    @org.junit.jupiter.api.AfterEach
    void forgetApprovals() throws IOException {
        Files.deleteIfExists(home.resolve(".idmtest/command-approvals.json"));
    }

    private Path openWorkspace(UiServer on) throws IOException {
        Path ws = temp.resolve("ws");
        InitCommand.run(ws, new PrintStream(OutputStream.nullOutputStream()));
        Response opened = UiHttp.send(on, "POST", "/api/workspaces/open",
                JSON.writeValueAsString(Map.of("path", ws.toString())));
        assertThat(opened.status()).as(opened.body()).isEqualTo(200);
        return ws;
    }

    private static JsonNode lab(UiServer on, String profile) throws IOException {
        Response response = UiHttp.get(on, "/api/lab?profile=" + profile);
        assertThat(response.status()).as(response.body()).isEqualTo(200);
        return JSON.readTree(response.body());
    }

    private static JsonNode system(JsonNode lab, String id) {
        for (JsonNode system : lab.get("systems")) {
            if (system.get("id").asString().equals(id)) {
                return system;
            }
        }
        throw new AssertionError("no system " + id + " in " + lab);
    }

    private static JsonNode field(JsonNode system, String key) {
        for (JsonNode field : system.get("fields")) {
            if (field.get("key").asString().equals(key)) {
                return field;
            }
        }
        throw new AssertionError("no field " + key + " in " + system);
    }

    private static Response put(UiServer on, String profile, String systemId, Map<String, String> values,
                                Map<String, String> secrets) throws IOException {
        return UiHttp.send(on, "PUT", "/api/lab?profile=" + profile, JSON.writeValueAsString(
                Map.of("systemId", systemId, "values", values, "secrets", secrets)));
    }

    private static List<String> snapshot(Path ws) throws IOException {
        List<String> all = new ArrayList<>();
        try (Stream<Path> files = Files.walk(ws)) {
            for (Path file : files.sorted().toList()) {
                all.add(ws.relativize(file) + (Files.isRegularFile(file) ? "=" + Files.readString(file) : ""));
            }
        }
        return all;
    }

    @Test
    @DisplayName("GET lists the systems the scenarios use, with their fields; it creates no file")
    void testReadNeededSystems() throws IOException {
        Path ws = openWorkspace(server);
        List<String> before = snapshot(ws);

        JsonNode ldapSystem = system(lab(server, "uat"), "ldap");

        assertThat(ldapSystem.get("kind").asString()).isEqualTo("ldap");
        assertThat(ldapSystem.get("name").asString()).isEqualTo("Directory");
        assertThat(ldapSystem.get("usedByScenarios").get(0).asString()).isEqualTo("example.yaml");
        assertThat(ldapSystem.get("status").asString()).isEqualTo("missing");
        assertThat(ldapSystem.get("lastTest").isNull()).isTrue();
        JsonNode url = field(ldapSystem, "url");
        assertThat(url.get("state").asString()).isEqualTo("not set");
        assertThat(url.get("secret").asBoolean()).isFalse();
        assertThat(url.get("label").asString()).isEqualTo("URL");
        JsonNode password = field(ldapSystem, "password");
        assertThat(password.get("secret").asBoolean()).isTrue();
        assertThat(password.get("value").isNull()).isTrue();
        assertThat(password.get("state").asString()).isEqualTo("not set");
        assertThat(snapshot(ws)).isEqualTo(before);
    }

    /** The keys of a template's fields, in order; {@code where} picks which. */
    private static List<String> templateKeys(JsonNode template, java.util.function.Predicate<JsonNode> where) {
        List<String> keys = new ArrayList<>();
        for (JsonNode field : template) {
            if (where.test(field)) {
                keys.add(field.get("key").asString());
            }
        }
        return keys;
    }

    @Test
    @DisplayName("GET sends the add form's field templates: every kind but command, as the server lists its fields")
    void testTemplates() throws IOException {
        openWorkspace(server);

        JsonNode templates = lab(server, "lab").get("templates");

        assertThat(templates).as("templates").isNotNull();
        assertThat(templates.properties().stream().map(Map.Entry::getKey).toList())
                .containsExactly("ldap", "database", "rest", "soap", "folder", "host", "key");
        JsonNode rest = templates.get("rest");
        assertThat(templateKeys(rest, f -> true)).containsExactly("label", "base-url", "username", "password", "use-oauth",
                "oauth-client-name", "client-id", "client-secret", "token-uri", "scope", "login.path", "login.username",
                "login.password", "login.username-field", "login.password-field", "login.token-from", "login.token-prefix",
                "login.relogin-on");
        assertThat(templateKeys(rest, f -> f.get("secret").asBoolean()))
                .containsExactly("password", "client-secret", "login.password");
        assertThat(templateKeys(templates.get("key"), f -> true)).containsExactly("key", "nonce-length", "tag-length");
        assertThat(templateKeys(templates.get("key"), f -> f.get("required").asBoolean())).containsExactly("key");
        assertThat(templateKeys(rest, f -> f.get("required").asBoolean())).containsExactly("base-url");
        assertThat(templateKeys(templates.get("ldap"), f -> f.get("required").asBoolean())).containsExactly("url");
        assertThat(templateKeys(templates.get("database"), f -> f.get("required").asBoolean())).containsExactly("jdbc-url");
        assertThat(templateKeys(templates.get("soap"), f -> f.get("required").asBoolean())).containsExactly("url");
        assertThat(templateKeys(templates.get("folder"), f -> f.get("required").asBoolean())).containsExactly("path");
        for (JsonNode template : templates) {
            for (JsonNode field : template) {
                assertThat(field.get("value").isNull()).as(field.toString()).isTrue();
                assertThat(field.get("state").asString()).as(field.toString()).isEqualTo("not set");
            }
        }
        assertThat(templates.get("ldap").get(1).get("label").asString()).isEqualTo("URL");
    }

    @Test
    @DisplayName("Templates' labels follow the request's language")
    void testTemplatesInSpanish() throws IOException {
        openWorkspace(server);

        Response spanish = UiHttp.send(server, "GET", "/api/lab?profile=lab", null, Map.of("Accept-Language", "es"));

        assertThat(spanish.status()).as(spanish.body()).isEqualTo(200);
        JsonNode folder = JSON.readTree(spanish.body()).get("templates").get("folder");
        JsonNode access = null;
        for (JsonNode field : folder) {
            if (field.get("key").asString().equals("access")) {
                access = field;
            }
        }
        assertThat(access).isNotNull();
        assertThat(access.get("label").asString()).isEqualTo("Acceso (read, write o read-write)");
    }

    @Test
    @DisplayName("A save answers with the templates too, so + add still has its form")
    void testTemplatesAfterSave() throws IOException {
        openWorkspace(server);

        Response saved = put(server, "lab", "ldap", Map.of("url", "ldap://lab.test:389"), Map.of());

        assertThat(saved.status()).as(saved.body()).isEqualTo(200);
        assertThat(JSON.readTree(saved.body()).get("templates").get("ldap")).hasSize(6);
    }

    @Test
    @DisplayName("A value from application.yml shows as inherited; saving writes an override to the profile file only")
    void testInheritedFromApplicationYml() throws IOException {
        Path ws = openWorkspace(server);
        Path shared = ws.resolve("config/application.yml");
        String sharedText = "# shared\nidm:\n  test:\n    ldap:\n      url: ldap://shared.test:389\n      base-dn: o=data\n";
        Files.writeString(shared, sharedText);

        JsonNode url = field(system(lab(server, "lab"), "ldap"), "url");
        assertThat(url.get("state").asString()).isEqualTo("application.yml");
        assertThat(url.get("value").asString()).isEqualTo("ldap://shared.test:389");

        Response saved = put(server, "lab", "ldap", Map.of("url", "ldap://lab.test:389"), Map.of());

        assertThat(saved.status()).as(saved.body()).isEqualTo(200);
        assertThat(Files.readString(shared)).isEqualTo(sharedText);
        String profile = Files.readString(ws.resolve("config/application-lab.yml"));
        assertThat(profile).contains("\n      url: ldap://lab.test:389   # replace with your directory\n",
                "# Settings for the \"lab\" profile", "#       base-dn: o=data");
        JsonNode after = system(lab(server, "lab"), "ldap");
        assertThat(field(after, "url").get("state").asString()).isEqualTo("set");
        assertThat(field(after, "url").get("value").asString()).isEqualTo("ldap://lab.test:389");
        assertThat(field(after, "base-dn").get("state").asString()).isEqualTo("application.yml");
    }

    @Test
    @DisplayName("Connection labels are profile-specific display names, not scenario identifiers")
    void testConnectionLabels() throws IOException {
        Path ws = openWorkspace(server);
        Files.writeString(ws.resolve("config/application.yml"),
                "idm:\n  test:\n    ldap:\n      url: ldap://shared.test:389\n      label: Shared directory\n");
        Files.writeString(ws.resolve("config/application-uat.yml"), "# UAT profile\n");

        JsonNode inherited = system(lab(server, "uat"), "ldap");
        assertThat(inherited.get("name").asString()).isEqualTo("Shared directory");
        assertThat(field(inherited, "label").get("state").asString()).isEqualTo("application.yml");
        assertThat(inherited.get("id").asString()).isEqualTo("ldap");

        Response saved = put(server, "lab", "ldap", Map.of("label", "Lab directory"), Map.of());
        assertThat(saved.status()).as(saved.body()).isEqualTo(200);
        assertThat(Files.readString(ws.resolve("config/application-lab.yml"))).contains("label: Lab directory");
        JsonNode labeled = system(lab(server, "lab"), "ldap");
        assertThat(labeled.get("name").asString()).isEqualTo("Lab directory");
        assertThat(field(labeled, "label").get("state").asString()).isEqualTo("set");
        assertThat(labeled.get("usedByScenarios")).isEqualTo(inherited.get("usedByScenarios"));
        assertThat(system(lab(server, "uat"), "ldap").get("name").asString()).isEqualTo("Shared directory");

        assertThat(put(server, "uat", "ldap", Map.of("label", ""), Map.of()).status()).isEqualTo(200);
        assertThat(system(lab(server, "uat"), "ldap").get("name").asString()).isEqualTo("Directory");
    }

    @Test
    @DisplayName("Every connection kind accepts a label without changing its identifier")
    void testLabelsForEveryKind() throws IOException {
        openWorkspace(server);
        Map<String, String> labels = Map.of(
                "directory:edirectory", "Directory for staging",
                "database:hr", "People database",
                "rest:idm", "Identity API",
                "soap", "SOAP services");
        for (Map.Entry<String, String> entry : labels.entrySet()) {
            Response saved = put(server, "lab", entry.getKey(), Map.of("label", entry.getValue()), Map.of());
            assertThat(saved.status()).as(entry.getKey() + " " + saved.body()).isEqualTo(200);
        }
        JsonNode view = lab(server, "lab");
        for (Map.Entry<String, String> entry : labels.entrySet()) {
            JsonNode connection = system(view, entry.getKey());
            assertThat(connection.get("id").asString()).isEqualTo(entry.getKey());
            assertThat(connection.get("name").asString()).isEqualTo(entry.getValue());
        }
    }

    @Test
    @DisplayName("An unused profile-owned connection can be deleted without changing its neighbors or secrets")
    void testDeleteUnusedConnection() throws IOException {
        Path ws = openWorkspace(server);
        Path profile = ws.resolve("config/application-lab.yml");
        Files.writeString(profile, "# Keep this header\r\nidm:\r\n  test:\r\n    databases:\r\n"
                + "      hr:\r\n        jdbc-url: jdbc:postgresql://hr/db\r\n"
                + "      spare:\r\n        jdbc-url: jdbc:postgresql://spare/db\r\n");
        Files.writeString(ws.resolve("secrets.env"), "KEPT=fake\n");
        JsonNode before = system(lab(server, "lab"), "database:hr");
        assertThat(before.get("deletion").get("allowed").asBoolean()).isTrue();

        Response removed = UiHttp.send(server, "DELETE", "/api/lab?profile=lab&systemId=database%3Ahr", null);

        assertThat(removed.status()).as(removed.body()).isEqualTo(200);
        assertThat(Files.readString(profile)).contains("# Keep this header\r\n", "spare:\r\n")
                .doesNotContain("hr:\r\n");
        assertThat(Files.readString(ws.resolve("secrets.env"))).isEqualTo("KEPT=fake\n");
        assertThat(removed.body()).doesNotContain("database:hr");
    }

    @Test
    @DisplayName("Deletion reports scenario, shared, default-directory and invalid-scenario blockers")
    void testDeleteBlockers() throws IOException {
        Path ws = openWorkspace(server);
        Path profile = ws.resolve("config/application-lab.yml");
        Files.writeString(profile, "idm:\n  test:\n    ldap:\n      url: ldap://test:389\n"
                + "    directories:\n      edirectory:\n        url: ldap://edir:389\n"
                + "    databases:\n      hr:\n        jdbc-url: jdbc:postgresql://hr/db\n"
                + "      spare:\n        jdbc-url: jdbc:postgresql://spare/db\n");
        Files.writeString(ws.resolve("config/application.yml"), "idm:\n  test:\n    databases:\n      hr:\n        username: shared\n");
        assertThat(system(lab(server, "lab"), "ldap").get("deletion").get("reason").asString()).isEqualTo("referenced");
        String before = Files.readString(profile);
        Response refused = UiHttp.send(server, "DELETE", "/api/lab?profile=lab&systemId=ldap", null);
        assertThat(refused.status()).isEqualTo(400);
        assertThat(Files.readString(profile)).isEqualTo(before);

        Files.writeString(profile, before.replace("    directories:", "    default-directory: edirectory\n    directories:"));
        assertThat(system(lab(server, "lab"), "directory:edirectory").get("deletion").get("reason").asString())
                .isEqualTo("default-directory");
        assertThat(system(lab(server, "lab"), "database:hr").get("deletion").get("reason").asString()).isEqualTo("shared");

        Files.writeString(ws.resolve("scenarios/broken.yaml"), "steps: [unterminated");
        JsonNode blocked = system(lab(server, "lab"), "database:spare").get("deletion");
        assertThat(blocked.get("reason").asString()).isEqualTo("invalid-scenario");
        assertThat(blocked.get("files").get(0).asString()).contains("broken.yaml");
    }

    @Test
    @DisplayName("A named default directory reference does not retain an unused legacy LDAP block")
    void testDeleteLegacyLdapWithNamedDefault() throws IOException {
        Path ws = openWorkspace(server);
        Files.delete(ws.resolve("scenarios/example.yaml"));
        Files.writeString(ws.resolve("config/application-lab.yml"), "idm:\n  test:\n    ldap:\n      url: ldap://legacy:389\n"
                + "    directories:\n      default:\n        url: ldap://named:389\n");
        Files.writeString(ws.resolve("scenarios/named-default.yaml"),
                "name: Named default\nsteps:\n  - ldap.search:\n      directory: default\n      filter: (uid=example)\n");

        JsonNode view = lab(server, "lab");
        assertThat(system(view, "directory:default").get("deletion").get("reason").asString())
                .isEqualTo("referenced");
        assertThat(system(view, "ldap").get("deletion").get("allowed").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("Delete rechecks scenarios after the panel was read")
    void testDeleteRechecksScenario() throws IOException {
        Path ws = openWorkspace(server);
        Path profile = ws.resolve("config/application-lab.yml");
        Files.writeString(profile, "idm:\n  test:\n    databases:\n      hr:\n        jdbc-url: jdbc:postgresql://hr/db\n");
        assertThat(system(lab(server, "lab"), "database:hr").get("deletion").get("allowed").asBoolean()).isTrue();
        Files.writeString(ws.resolve("scenarios/use-hr.yaml"),
                "name: Use HR\nsteps:\n  - db.query:\n      database: hr\n      sql: select 1\n");
        String before = Files.readString(profile);
        Response refused = UiHttp.send(server, "DELETE", "/api/lab?profile=lab&systemId=database%3Ahr", null);
        assertThat(refused.status()).as(refused.body()).isEqualTo(400);
        assertThat(JSON.readTree(refused.body()).get("key").asString()).isEqualTo("ui.lab.deleteBlocked.referenced");
        assertThat(JSON.readTree(refused.body()).get("message").asString())
                .isEqualTo("cannot delete database:hr: these scenarios use it: use-hr.yaml");
        Response spanish = UiHttp.send(server, "DELETE", "/api/lab?profile=lab&systemId=database%3Ahr", null,
                Map.of("Accept-Language", "es"));
        assertThat(JSON.readTree(spanish.body()).get("message").asString())
                .isEqualTo("no se puede eliminar database:hr: estos escenarios la usan: use-hr.yaml");
        assertThat(Files.readString(profile)).isEqualTo(before);
    }

    @Test
    @DisplayName("A block Delete cannot remove alone is a conflict, and a dynamic name is explained")
    void testDeleteMessages() throws IOException {
        Path ws = openWorkspace(server);
        Files.delete(ws.resolve("scenarios/example.yaml"));
        Path profile = ws.resolve("config/application-lab.yml");
        Files.writeString(profile, "idm:\n  test:\n    databases:\n      hr: {jdbc-url: jdbc:postgresql://hr/db}\n");
        String before = Files.readString(profile);

        Response conflict = UiHttp.send(server, "DELETE", "/api/lab?profile=lab&systemId=database%3Ahr", null);

        assertThat(conflict.status()).as(conflict.body()).isEqualTo(409);
        assertThat(JSON.readTree(conflict.body()).get("message").asString()).isEqualTo("cannot delete database:hr: its settings"
                + " cannot be removed from config/application-lab.yml without changing others; edit the file by hand");
        assertThat(Files.readString(profile)).isEqualTo(before);

        Files.writeString(ws.resolve("scenarios/dynamic.yaml"),
                "name: Dynamic\nsteps:\n  - db.query:\n      database: ${which}\n      sql: select 1\n");
        Response uncertain = UiHttp.send(server, "DELETE", "/api/lab?profile=lab&systemId=database%3Ahr", null);
        assertThat(JSON.readTree(uncertain.body()).get("message").asString()).isEqualTo("cannot delete database:hr: whether"
                + " these scenarios use it is not known, because they do not load or name connections with ${...}:"
                + " dynamic.yaml");
    }

    @Test
    @DisplayName("A dynamic target and an environment-owned connection cannot be deleted")
    void testDeleteDynamicAndEnvironment() throws IOException {
        Path ws = openWorkspace(server);
        Files.writeString(ws.resolve("config/application-lab.yml"),
                "idm:\n  test:\n    databases:\n      hr:\n        jdbc-url: jdbc:postgresql://hr/db\n");
        Files.writeString(ws.resolve("scenarios/dynamic.yaml"),
                "name: Dynamic\nsteps:\n  - db.query:\n      database: ${which}\n      sql: select 1\n");
        JsonNode gate = system(lab(server, "lab"), "database:hr").get("deletion");
        assertThat(gate.get("allowed").asBoolean()).isFalse();
        assertThat(gate.get("reason").asString()).isEqualTo("invalid-scenario");
        assertThat(gate.get("files").get(0).asString()).contains("dynamic.yaml");

        Path envWs = openWorkspace(envServer);
        Files.writeString(envWs.resolve("config/application-lab.yml"),
                "idm:\n  test:\n    ldap:\n      label: Environment directory\n");
        assertThat(system(lab(envServer, "lab"), "ldap").get("deletion").get("reason").asString())
                .isEqualTo("environment");
    }

    @Test
    @DisplayName("A profile label override cannot delete a connection owned by shared configuration")
    void testDeleteSharedLabelOverride() throws IOException {
        Path ws = openWorkspace(server);
        Files.writeString(ws.resolve("config/application.yml"),
                "idm:\n  test:\n    databases:\n      hr:\n        jdbc-url: jdbc:postgresql://shared/hr\n");
        Files.writeString(ws.resolve("config/application-lab.yml"),
                "idm:\n  test:\n    databases:\n      hr:\n        label: Lab people\n");
        JsonNode gate = system(lab(server, "lab"), "database:hr").get("deletion");
        assertThat(gate.get("reason").asString()).isEqualTo("shared");
        assertThat(UiHttp.send(server, "DELETE", "/api/lab?profile=lab&systemId=database%3Ahr", null).status())
                .isEqualTo(400);
    }

    @Test
    @DisplayName("An unused block of each connection kind can be deleted")
    void testDeleteEveryKind() throws IOException {
        Path ws = openWorkspace(server);
        Files.delete(ws.resolve("scenarios/example.yaml"));
        Path profile = ws.resolve("config/application-lab.yml");
        Files.writeString(profile, "idm:\n  test:\n    ldap:\n      url: ldap://test:389\n"
                + "    directories:\n      ad:\n        url: ldap://ad:389\n"
                + "    databases:\n      hr:\n        jdbc-url: jdbc:postgresql://hr/db\n"
                + "    rest:\n      idm:\n        base-url: https://idm.test/api\n"
                + "    soap:\n      url: https://idm.test/soap\n");
        for (String id : List.of("ldap", "directory:ad", "database:hr", "rest:idm", "soap")) {
            String encoded = URLEncoder.encode(id, StandardCharsets.UTF_8);
            Response removed = UiHttp.send(server, "DELETE", "/api/lab?profile=lab&systemId=" + encoded, null);
            assertThat(removed.status()).as(id + " " + removed.body()).isEqualTo(200);
        }
        assertThat(ProfileYamlEditor.flatten(Files.readString(profile))).isEmpty();
    }

    @Test
    @DisplayName("A symlinked profile file outside the workspace is never changed by Delete")
    void testDeleteRefusesSymlinkedProfile() throws IOException {
        Path ws = openWorkspace(server);
        Path profile = ws.resolve("config/application-lab.yml");
        Path outside = temp.resolve("outside-profile.yml");
        String content = "idm:\n  test:\n    databases:\n      hr:\n        jdbc-url: jdbc:postgresql://hr/db\n";
        Files.writeString(outside, content);
        Files.delete(profile);
        Files.createSymbolicLink(profile, outside);

        Response refused = UiHttp.send(server, "DELETE", "/api/lab?profile=lab&systemId=database%3Ahr", null);

        assertThat(refused.status()).as(refused.body()).isEqualTo(400);
        assertThat(Files.readString(outside)).isEqualTo(content);
    }

    @Test
    @DisplayName("A saved password goes to secrets.env and never comes back: not in the lab, tree, health or page")
    void testSecretNeverReturned() throws IOException {
        Path ws = openWorkspace(server);

        Response saved = put(server, "lab", "ldap", Map.of("url", ldap.getUrl(), "user-dn", BIND_DN),
                Map.of("password", BIND_PASSWORD));

        assertThat(saved.status()).as(saved.body()).isEqualTo(200);
        assertThat(saved.body()).doesNotContain(BIND_PASSWORD);
        assertThat(SecretsEnv.read(ws.resolve("secrets.env"))).containsEntry("IDM_TEST_LDAP_PASSWORD", BIND_PASSWORD);
        String profile = Files.readString(ws.resolve("config/application-lab.yml"));
        assertThat(profile).contains("\n      password: ${IDM_TEST_LDAP_PASSWORD}\n").doesNotContain(BIND_PASSWORD);
        JsonNode password = field(system(lab(server, "lab"), "ldap"), "password");
        assertThat(password.get("state").asString()).isEqualTo("set");
        assertThat(password.get("value").isNull()).isTrue();

        for (String path : List.of("/api/lab?profile=lab", "/api/files/tree", "/api/health", "/",
                "/api/files?path=" + URLEncoder.encode("config/application-lab.yml", StandardCharsets.UTF_8))) {
            Response response = UiHttp.get(server, path);
            assertThat(response.status()).as(path).isEqualTo(200);
            assertThat(response.body()).as(path).doesNotContain(BIND_PASSWORD);
        }
    }

    @Test
    @DisplayName("Values from the environment show as such, never with a secret's value, and cannot be saved")
    void testEnvironmentValues() throws IOException {
        openWorkspace(envServer);

        Response raw = UiHttp.get(envServer, "/api/lab?profile=lab");
        assertThat(raw.body()).doesNotContain(ENV_PASSWORD);
        JsonNode ldapSystem = system(JSON.readTree(raw.body()), "ldap");
        assertThat(field(ldapSystem, "url").get("state").asString()).isEqualTo("environment");
        assertThat(field(ldapSystem, "url").get("value").asString()).isEqualTo("ldap://env-directory.test:389");
        assertThat(field(ldapSystem, "password").get("state").asString()).isEqualTo("environment");
        assertThat(field(ldapSystem, "password").get("value").isNull()).isTrue();

        Response url = put(envServer, "lab", "ldap", Map.of("url", "ldap://other.test:389"), Map.of());
        assertThat(url.status()).isEqualTo(400);
        assertThat(JSON.readTree(url.body()).get("key").asString()).isEqualTo("ui.lab.fromEnvironment");
        assertThat(url.body()).contains("IDM_TEST_LDAP_URL");

        Response password = put(envServer, "lab", "ldap", Map.of(), Map.of("password", "fake-typed-password"));
        assertThat(password.status()).isEqualTo(400);
        assertThat(JSON.readTree(password.body()).get("key").asString()).isEqualTo("ui.lab.fromEnvironment");
        assertThat(password.body()).doesNotContain("fake-typed-password", ENV_PASSWORD);
    }

    @Test
    @DisplayName("Test connection saves nothing; a pass makes the system ready once those values are saved")
    void testReadyAfterPassingTest() throws IOException {
        Path ws = openWorkspace(server);
        List<String> before = snapshot(ws);
        Map<String, Object> form = new LinkedHashMap<>();
        form.put("systemId", "ldap");
        form.put("profile", "lab");
        form.put("values", Map.of("url", ldap.getUrl(), "base-dn", BASE_DN, "user-dn", BIND_DN));
        form.put("secrets", Map.of("password", BIND_PASSWORD));

        Response tested = UiHttp.send(server, "POST", "/api/lab/test", JSON.writeValueAsString(form));

        assertThat(tested.status()).as(tested.body()).isEqualTo(200);
        JsonNode result = JSON.readTree(tested.body());
        assertThat(result.get("ok").asBoolean()).as(tested.body()).isTrue();
        assertThat(result.get("message").asString()).isEqualTo("Connected · bind OK");
        assertThat(result.has("millis")).isTrue();
        assertThat(snapshot(ws)).isEqualTo(before);
        assertThat(system(lab(server, "lab"), "ldap").get("status").asString()).isEqualTo("missing");

        Response saved = put(server, "lab", "ldap", Map.of("url", ldap.getUrl(), "base-dn", BASE_DN, "user-dn", BIND_DN),
                Map.of("password", BIND_PASSWORD));
        assertThat(saved.status()).as(saved.body()).isEqualTo(200);
        JsonNode ready = system(lab(server, "lab"), "ldap");
        assertThat(ready.get("status").asString()).isEqualTo("ready");
        assertThat(ready.get("lastTest").get("ok").asBoolean()).isTrue();

        put(server, "lab", "ldap", Map.of("user-dn", "cn=other,dc=test,dc=com"), Map.of());
        JsonNode changed = system(lab(server, "lab"), "ldap");
        assertThat(changed.get("status").asString()).isEqualTo("untested");
        assertThat(changed.get("lastTest").isNull()).isTrue();
    }

    @Test
    @DisplayName("A failed test reports the reason, masked, and the password left as dots is the saved one")
    void testFailedTestUsesSavedSecret() throws IOException {
        openWorkspace(server);
        put(server, "lab", "ldap", Map.of("url", ldap.getUrl(), "user-dn", BIND_DN), Map.of("password", "fake-wrong-pass-3"));

        Response tested = UiHttp.send(server, "POST", "/api/lab/test", JSON.writeValueAsString(
                Map.of("systemId", "ldap", "profile", "lab", "values", Map.of(), "secrets", Map.of())));

        JsonNode result = JSON.readTree(tested.body());
        assertThat(result.get("ok").asBoolean()).isFalse();
        assertThat(result.get("message").asString()).startsWith("credentials rejected");
        assertThat(tested.body()).doesNotContain("fake-wrong-pass-3");
        JsonNode untested = system(lab(server, "lab"), "ldap");
        assertThat(untested.get("status").asString()).isEqualTo("untested");
        assertThat(untested.get("lastTest").get("ok").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("A login target saves its login block, its password only to secrets.env, never returned (ITF-78)")
    void testSaveLoginTarget() throws IOException {
        Path ws = openWorkspace(server);

        Response saved = put(server, "lab", "rest:usermgmt", Map.of("base-url", "https://api.example.com/api",
                "login.path", "/auth-server/login", "login.username", "svc", "login.relogin-on", "401, 403"),
                Map.of("login.password", "fake-login-pass-7"));

        assertThat(saved.status()).as(saved.body()).isEqualTo(200);
        assertThat(saved.body()).doesNotContain("fake-login-pass-7");
        assertThat(SecretsEnv.read(ws.resolve("secrets.env")))
                .containsEntry("IDM_TEST_REST_USERMGMT_LOGIN_PASSWORD", "fake-login-pass-7");
        assertThat(Files.readString(ws.resolve("config/application-lab.yml")))
                .contains("        login:\n          path: /auth-server/login\n          username: svc\n")
                .contains("password: ${IDM_TEST_REST_USERMGMT_LOGIN_PASSWORD}")
                .doesNotContain("fake-login-pass-7");
        JsonNode target = system(lab(server, "lab"), "rest:usermgmt");
        assertThat(field(target, "login.password").get("state").asString()).isEqualTo("set");
        assertThat(field(target, "login.password").get("value").isNull()).isTrue();
        assertThat(field(target, "login.path").get("required").asBoolean()).isTrue();
        assertThat(lab(server, "lab").toString()).doesNotContain("fake-login-pass-7");
    }

    @Test
    @DisplayName("A login block beside Use OAuth or a username is refused on save (ITF-78)")
    void testSaveLoginConflict() throws IOException {
        openWorkspace(server);

        Response oauth = put(server, "lab", "rest:usermgmt", Map.of("base-url", "https://api.example.com/api",
                "use-oauth", "true", "oauth-client-name", "c", "login.path", "/auth-server/login"), Map.of());
        Response basic = put(server, "lab", "rest:other", Map.of("base-url", "https://api.example.com/api",
                "username", "svc", "login.path", "/auth-server/login"), Map.of());

        assertThat(oauth.status()).as(oauth.body()).isEqualTo(400);
        assertThat(oauth.body()).contains("login");
        assertThat(basic.status()).as(basic.body()).isEqualTo(400);
    }

    @Test
    @DisplayName("An encryption key saves to secrets.env, is never returned, and Test connection checks it offline (ITF-78)")
    void testEncryptionKey() throws IOException {
        Path ws = openWorkspace(server);
        String key = java.util.Base64.getEncoder().encodeToString(new byte[32]);
        String shortKey = java.util.Base64.getEncoder().encodeToString(new byte[20]);

        Response saved = put(server, "lab", "key:usermgmt", Map.of(), Map.of("key", key));

        assertThat(saved.status()).as(saved.body()).isEqualTo(200);
        assertThat(SecretsEnv.read(ws.resolve("secrets.env"))).containsEntry("IDM_TEST_ENCRYPTION_USERMGMT_KEY", key);
        JsonNode view = lab(server, "lab");
        assertThat(view.toString()).doesNotContain(key);
        assertThat(field(system(view, "key:usermgmt"), "key").get("state").asString()).isEqualTo("set");

        Response good = UiHttp.send(server, "POST", "/api/lab/test", JSON.writeValueAsString(
                Map.of("systemId", "key:usermgmt", "profile", "lab", "values", Map.of(), "secrets", Map.of())));
        Response bad = UiHttp.send(server, "POST", "/api/lab/test", JSON.writeValueAsString(
                Map.of("systemId", "key:usermgmt", "profile", "lab", "values", Map.of(), "secrets", Map.of("key", shortKey))));

        assertThat(JSON.readTree(good.body()).get("ok").asBoolean()).as(good.body()).isTrue();
        JsonNode failed = JSON.readTree(bad.body());
        assertThat(failed.get("ok").asBoolean()).isFalse();
        assertThat(failed.get("message").asString()).contains("16, 24 or 32 bytes");
        assertThat(good.body() + bad.body()).doesNotContain(key).doesNotContain(shortKey);
    }

    @Test
    @DisplayName("A group file's test cases count as the file: a system one case uses names the file once")
    void testGroupFileUsesSystems() throws IOException {
        Path ws = openWorkspace(server);
        Files.writeString(ws.resolve("scenarios/group.yaml"), """
                name: Group
                tests:
                  - name: one
                    steps:
                      - db.verify:
                          database: hr
                          sql: select 1
                  - name: two
                    steps:
                      - db.verify:
                          database: hr
                          sql: select 2
                  - name: three
                    steps:
                      - db.verify:
                          database: payroll
                          sql: select 3
                """);

        JsonNode view = lab(server, "lab");

        assertThat(system(view, "database:hr").get("usedByScenarios").toString()).isEqualTo("[\"group.yaml\"]");
        assertThat(system(view, "database:payroll").get("usedByScenarios").toString()).isEqualTo("[\"group.yaml\"]");
    }

    @Test
    @DisplayName("A new system can be added; its secret is named as the runner documents and referenced from the profile")
    void testAddDatabase() throws IOException {
        Path ws = openWorkspace(server);

        Response saved = put(server, "lab", "database:hr", Map.of("jdbc-url", "jdbc:postgresql://db.test:5432/hr",
                "username", "tester"), Map.of("password", "fake-db-password-4"));

        assertThat(saved.status()).as(saved.body()).isEqualTo(200);
        assertThat(SecretsEnv.read(ws.resolve("secrets.env")))
                .containsEntry("IDM_TEST_DATABASES_HR_PASSWORD", "fake-db-password-4");
        assertThat(Files.readString(ws.resolve("config/application-lab.yml")))
                .contains("    databases:\n      hr:\n        jdbc-url: jdbc:postgresql://db.test:5432/hr\n"
                        + "        username: tester\n        password: ${IDM_TEST_DATABASES_HR_PASSWORD}\n");
        JsonNode hr = system(lab(server, "lab"), "database:hr");
        assertThat(hr.get("usedByScenarios").size()).isZero();
        assertThat(field(hr, "password").get("state").asString()).isEqualTo("set");
    }

    /** The value of CMD_TOKEN in secrets.env: no response may carry it. */
    private static final String COMMAND_TOKEN = "fake-command-token-7Qp";

    /** Registers java-version (with a secret argument by reference) in the lab profile, and a scenario using it. */
    private static void commandWorkspace(Path ws, String extraArg) throws IOException {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString().replace("'", "''");
        Path settings = ws.resolve("config/application-lab.yml");
        Path template = ws.resolve("config/application-lab.yml.orig");
        if (!Files.exists(template)) {
            Files.copy(settings, template);
        }
        Files.writeString(settings, Files.readString(template)
                + "idm:\n  test:\n    commands:\n      java-version:\n        executable: '" + java + "'\n"
                + "        args: [\"-version\"" + extraArg + "]\n"
                + "        env:\n          CMD_TOKEN: ${CMD_TOKEN}\n"
                + "        params:\n          driver: '[a-z]+'\n");
        Files.writeString(ws.resolve("secrets.env"), "CMD_TOKEN=" + COMMAND_TOKEN + "\n");
        Files.writeString(ws.resolve("scenarios/java.yaml"), """
                name: Java
                steps:
                  - exec.verify:
                      command: java-version
                      expect: { exitCode: 0 }
                  - exec.run:
                      command: ghost
                """);
    }

    @Test
    @DisplayName("A registered command is listed as written, read-only, and approved on this machine only as the panel showed it")
    void testCommandSystem() throws IOException {
        Path ws = openWorkspace(server);
        commandWorkspace(ws, "");
        Path approvals = home.resolve(".idmtest/command-approvals.json");

        Response first = UiHttp.get(server, "/api/lab?profile=lab");
        assertThat(first.status()).as(first.body()).isEqualTo(200);
        assertThat(first.body()).doesNotContain(COMMAND_TOKEN);
        JsonNode command = system(JSON.readTree(first.body()), "command:java-version");
        assertThat(command.get("kind").asString()).isEqualTo("command");
        assertThat(command.get("name").asString()).isEqualTo("Command java-version");
        assertThat(command.get("usedByScenarios").toString()).isEqualTo("[\"java.yaml\"]");
        assertThat(command.get("status").asString()).isEqualTo("missing");
        assertThat(command.get("fields")).isEmpty();
        assertThat(command.get("deletion").get("allowed").asBoolean()).isFalse();
        JsonNode definition = command.get("command");
        assertThat(definition.get("approval").asString()).isEqualTo("not-approved");
        assertThat(definition.get("args").toString()).isEqualTo("[\"-version\"]");
        assertThat(definition.get("env").toString()).isEqualTo("[\"CMD_TOKEN\"]");
        assertThat(definition.get("params").get("driver").asString()).isEqualTo("[a-z]+");
        assertThat(definition.get("timeoutSeconds").asLong()).isEqualTo(60);
        assertThat(definition.get("exitCodes").toString()).isEqualTo("[0]");
        String hash = definition.get("hash").asString();
        assertThat(hash).matches("[0-9a-f]{64}");
        JsonNode ghost = system(JSON.readTree(first.body()), "command:ghost").get("command");
        assertThat(ghost.get("approval").asString()).isEqualTo("not-registered");
        assertThat(ghost.get("hash").isNull()).isTrue();

        Response edit = put(server, "lab", "command:java-version", Map.of("executable", "/bin/sh"), Map.of());
        assertThat(edit.status()).isEqualTo(400);
        assertThat(key(edit)).isEqualTo("ui.lab.command.readOnly");
        Response unknown = approve(server, "ghost", hash);
        assertThat(unknown.status()).isEqualTo(400);
        assertThat(key(unknown)).isEqualTo("ui.lab.command.unknown");
        Response stale = approve(server, "java-version", "0".repeat(64));
        assertThat(stale.status()).as(stale.body()).isEqualTo(409);
        assertThat(key(stale)).isEqualTo("ui.lab.command.changed");
        assertThat(approvals).doesNotExist();

        Response approved = approve(server, "java-version", hash);
        assertThat(approved.status()).as(approved.body()).isEqualTo(200);
        assertThat(approved.body()).doesNotContain(COMMAND_TOKEN);
        JsonNode ready = system(JSON.readTree(approved.body()), "command:java-version");
        assertThat(ready.get("status").asString()).isEqualTo("ready");
        assertThat(ready.get("command").get("approval").asString()).isEqualTo("approved");
        assertThat(Files.readString(approvals)).contains(hash).doesNotContain(COMMAND_TOKEN);

        // a changed definition is no longer approved, and shows a new hash to approve
        commandWorkspace(ws, ", \"-showversion\"");
        JsonNode changed = system(lab(server, "lab"), "command:java-version");
        assertThat(changed.get("status").asString()).isEqualTo("missing");
        assertThat(changed.get("command").get("approval").asString()).isEqualTo("changed");
        assertThat(changed.get("command").get("hash").asString()).isNotEqualTo(hash);
        Response old = approve(server, "java-version", hash);
        assertThat(old.status()).isEqualTo(409);
    }

    // --- hosts (ITF-75) ----------------------------------------------------------------------

    private static final String SSH_PASSWORD = com.idm.test.utils.ssh.EmbeddedSshServer.PASSWORD;

    /** A workspace with host 'idm-server' for {@code ssh}, pinned to {@code hostKey}, and two commands on it. */
    private static void hostWorkspace(Path ws, com.idm.test.utils.ssh.EmbeddedSshServer ssh, String hostKey)
            throws IOException {
        Path settings = ws.resolve("config/application-lab.yml");
        Path template = ws.resolve("config/application-lab.yml.orig");
        if (!Files.exists(template)) {
            Files.copy(settings, template);
        }
        Files.writeString(settings, Files.readString(template) + """
                idm:
                  test:
                    hosts:
                      idm-server:
                        address: 127.0.0.1
                        port: %d
                        user: %s
                        host-key: "%s"
                        password: ${IDM_SSH_PASSWORD}
                    commands:
                      state:
                        host: idm-server
                        executable: /bin/echo
                        args: ["state"]
                      start:
                        host: idm-server
                        executable: /bin/echo
                        args: ["start"]
                """.formatted(ssh.port(), com.idm.test.utils.ssh.EmbeddedSshServer.USER, hostKey));
        Files.writeString(ws.resolve("secrets.env"), "IDM_SSH_PASSWORD=" + SSH_PASSWORD + "\n");
    }

    private static Response testHost(UiServer on, Map<String, String> values) throws IOException {
        Map<String, Object> form = new LinkedHashMap<>();
        form.put("systemId", "host:idm-server");
        form.put("profile", "lab");
        form.put("values", values);
        form.put("secrets", Map.of());
        return UiHttp.send(on, "POST", "/api/lab/test", JSON.writeValueAsString(form));
    }

    private static Response approveHost(UiServer on, String hash) throws IOException {
        return UiHttp.send(on, "POST", "/api/lab/hosts/approve?profile=lab",
                JSON.writeValueAsString(Map.of("name", "idm-server", "hash", hash)));
    }

    @Test
    @DisplayName("The host template lists the host fields, with the password and passphrase secret")
    void testHostTemplate() throws IOException {
        openWorkspace(server);
        JsonNode host = lab(server, "lab").get("templates").get("host");
        assertThat(templateKeys(host, f -> true)).containsExactly("label", "address", "port", "user", "host-key",
                "password", "private-key-file", "private-key-passphrase");
        assertThat(templateKeys(host, f -> f.get("secret").asBoolean())).containsExactly("password",
                "private-key-passphrase");
        assertThat(templateKeys(host, f -> f.get("required").asBoolean())).containsExactly("address", "user", "host-key");
    }

    @Test
    @DisplayName("Saving a host writes its password to secrets.env behind a reference, never into a response")
    void testSaveHostWritesSecretReference() throws IOException {
        Path ws = openWorkspace(server);
        Response saved = put(server, "lab", "host:idm-server", Map.of("address", "idm.lab.example.org",
                "user", "idmtest", "host-key", HostKeyFixture.LINE), Map.of("password", "fake-ssh-pw-9Zq"));
        assertThat(saved.status()).as(saved.body()).isEqualTo(200);
        assertThat(saved.body()).doesNotContain("fake-ssh-pw-9Zq");
        String yaml = Files.readString(ws.resolve("config/application-lab.yml"));
        assertThat(yaml).contains("hosts:", "idm-server:", "address: idm.lab.example.org").containsPattern(
                "password: \\$\\{[A-Z_]+}").doesNotContain("fake-ssh-pw-9Zq");
        assertThat(Files.readString(ws.resolve("secrets.env"))).contains("fake-ssh-pw-9Zq");
        JsonNode host = system(JSON.readTree(saved.body()), "host:idm-server");
        assertThat(host.get("kind").asString()).isEqualTo("host");
        assertThat(field(host, "password").get("state").asString()).isEqualTo("set");
    }

    @Test
    @DisplayName("A host lists the commands that use it, how many need approval, and is approved with a command")
    void testHostViewListsCommandsAndApprovals() throws Exception {
        try (com.idm.test.utils.ssh.EmbeddedSshServer ssh = new com.idm.test.utils.ssh.EmbeddedSshServer()) {
            Path ws = openWorkspace(server);
            hostWorkspace(ws, ssh, ssh.hostKeyLine());
            JsonNode lab = lab(server, "lab");
            JsonNode host = system(lab, "host:idm-server").get("host");
            assertThat(host.get("approval").asString()).isEqualTo("not-approved");
            assertThat(host.get("commands").toString()).isEqualTo("[\"start\",\"state\"]");
            assertThat(host.get("commandsNeedingApproval").asInt()).isEqualTo(2);
            assertThat(host.get("address").asString()).isEqualTo("127.0.0.1");
            assertThat(host.get("user").asString()).isEqualTo(com.idm.test.utils.ssh.EmbeddedSshServer.USER);
            assertThat(host.get("keyType").asString()).isEqualTo("ssh-ed25519");
            assertThat(host.get("fingerprint").asString()).startsWith("SHA256:");
            assertThat(host.get("credential").asString()).isEqualTo("password ${IDM_SSH_PASSWORD}");
            assertThat(system(lab, "command:state").get("command").get("host").asString()).isEqualTo("idm-server");
            // approving the command approves the host, so its entry shows what the host approval covers
            JsonNode settings = system(lab, "command:state").get("command").get("hostSettings");
            assertThat(settings.get("address").asString()).isEqualTo("127.0.0.1");
            assertThat(settings.get("port").asInt()).isEqualTo(ssh.port());
            assertThat(settings.get("fingerprint").asString())
                    .isEqualTo(com.idm.test.connector.exec.remote.HostKey.parse(ssh.hostKeyLine()).fingerprint());
            assertThat(settings.get("credential").asString()).isEqualTo("password ${IDM_SSH_PASSWORD}");

            String hash = system(lab, "command:state").get("command").get("hash").asString();
            Response approved = approve(server, "state", hash);
            assertThat(approved.status()).as(approved.body()).isEqualTo(200);
            JsonNode after = system(JSON.readTree(approved.body()), "host:idm-server").get("host");
            assertThat(after.get("approval").asString()).isEqualTo("approved");
            assertThat(after.get("commandsNeedingApproval").asInt()).isEqualTo(1);
            assertThat(approved.body()).doesNotContain(SSH_PASSWORD);
        }
    }

    @Test
    @DisplayName("Test connection never logs in to a host this machine has not approved")
    void testTestConnectionRefusesUnapprovedHost() throws Exception {
        try (com.idm.test.utils.ssh.EmbeddedSshServer ssh = new com.idm.test.utils.ssh.EmbeddedSshServer()) {
            Path ws = openWorkspace(server);
            hostWorkspace(ws, ssh, ssh.hostKeyLine());
            Response tested = testHost(server, Map.of());
            assertThat(tested.status()).as(tested.body()).isEqualTo(200);
            JsonNode result = JSON.readTree(tested.body());
            assertThat(result.get("ok").asBoolean()).isFalse();
            assertThat(result.get("message").asString()).contains("not approved on this machine");
            assertThat(ssh.connections()).isZero();
        }
    }

    @Test
    @DisplayName("Test connection logs in once the host is approved as shown, step by step")
    void testTestConnectionAfterApproval() throws Exception {
        try (com.idm.test.utils.ssh.EmbeddedSshServer ssh = new com.idm.test.utils.ssh.EmbeddedSshServer()) {
            Path ws = openWorkspace(server);
            hostWorkspace(ws, ssh, ssh.hostKeyLine());
            String hash = system(lab(server, "lab"), "host:idm-server").get("host").get("hash").asString();
            Response approved = approveHost(server, hash);
            assertThat(approved.status()).as(approved.body()).isEqualTo(200);
            Response tested = testHost(server, Map.of());
            JsonNode result = JSON.readTree(tested.body());
            assertThat(result.get("ok").asBoolean()).as(tested.body()).isTrue();
            assertThat(result.get("message").asString())
                    .isEqualTo("Connected · host key matches · logged in · the shell passed the quoting check");
            assertThat(tested.body()).doesNotContain(SSH_PASSWORD);
            assertThat(system(lab(server, "lab"), "host:idm-server").get("status").asString()).isEqualTo("ready");
        }
    }

    @Test
    @DisplayName("Approving a host that changed since the panel showed it is refused")
    void testApproveStaleHostConflicts() throws Exception {
        try (com.idm.test.utils.ssh.EmbeddedSshServer ssh = new com.idm.test.utils.ssh.EmbeddedSshServer()) {
            Path ws = openWorkspace(server);
            hostWorkspace(ws, ssh, ssh.hostKeyLine());
            String hash = system(lab(server, "lab"), "host:idm-server").get("host").get("hash").asString();
            Path settings = ws.resolve("config/application-lab.yml");
            Files.writeString(settings, Files.readString(settings).replace("address: 127.0.0.1", "address: localhost"));
            Response stale = approveHost(server, hash);
            assertThat(stale.status()).as(stale.body()).isEqualTo(409);
            assertThat(key(stale)).isEqualTo("ui.lab.host.changed");
        }
    }

    @Test
    @DisplayName("A host is tested only as saved: form values are refused")
    void testHostTestRefusesFormValues() throws Exception {
        try (com.idm.test.utils.ssh.EmbeddedSshServer ssh = new com.idm.test.utils.ssh.EmbeddedSshServer()) {
            Path ws = openWorkspace(server);
            hostWorkspace(ws, ssh, ssh.hostKeyLine());
            Response tested = testHost(server, Map.of("address", "x"));
            assertThat(tested.status()).as(tested.body()).isEqualTo(400);
            assertThat(key(tested)).isEqualTo("ui.lab.host.saveFirst");
            assertThat(ssh.connections()).isZero();
        }
    }

    @Test
    @DisplayName("A key mismatch shows both fingerprints, never the presented key")
    void testHostKeyMismatchShowsBothFingerprints() throws Exception {
        try (com.idm.test.utils.ssh.EmbeddedSshServer ssh = new com.idm.test.utils.ssh.EmbeddedSshServer()) {
            Path ws = openWorkspace(server);
            hostWorkspace(ws, ssh, HostKeyFixture.LINE);
            String hash = system(lab(server, "lab"), "host:idm-server").get("host").get("hash").asString();
            approveHost(server, hash);
            JsonNode result = JSON.readTree(testHost(server, Map.of()).body());
            assertThat(result.get("ok").asBoolean()).isFalse();
            String presented = com.idm.test.connector.exec.remote.HostKey.parse(ssh.hostKeyLine()).fingerprint();
            assertThat(result.get("message").asString()).contains(presented, HostKeyFixture.FINGERPRINT)
                    .doesNotContain(ssh.hostKeyLine().split(" ")[1]);
        }
    }

    /** A host key nobody's server has, with its fingerprint as ssh-keygen printed it. */
    private static final class HostKeyFixture {
        static final String LINE =
                "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIPEtvLILSVo+9v/GfuL1fR6vi3DGgCgUeRdwijih1ZAs fixture";
        static final String FINGERPRINT = "SHA256:qEJXrtUDM2Tp1vROnkyqBu+6e/X+wQbrJv/AipOJygU";
    }

    private static Response approve(UiServer on, String name, String hash) throws IOException {
        return UiHttp.send(on, "POST", "/api/lab/commands/approve?profile=lab",
                JSON.writeValueAsString(Map.of("name", name, "hash", hash)));
    }

    private static String key(Response response) {
        return JSON.readTree(response.body()).get("key").asString();
    }

    @Test
    @DisplayName("A folder the scenarios use is listed, saved, tested and made ready; its path appears only in its own field")
    void testFolderSystem() throws IOException {
        Path ws = openWorkspace(server);
        Files.writeString(ws.resolve("scenarios/files.yaml"), """
                name: Files
                steps:
                  - file.verify:
                      folder: hr-out
                      file: "*.csv"
                      expect: { rowCount: 1 }
                """);
        Path folder = Files.createDirectories(temp.resolve("exchange/hr-out"));
        String path = folder.toAbsolutePath().toString();

        JsonNode missing = system(lab(server, "lab"), "folder:hr-out");
        assertThat(missing.get("kind").asString()).isEqualTo("folder");
        assertThat(missing.get("name").asString()).isEqualTo("Folder hr-out");
        assertThat(missing.get("usedByScenarios").get(0).asString()).isEqualTo("files.yaml");
        assertThat(missing.get("status").asString()).isEqualTo("missing");
        assertThat(field(missing, "path").get("required").asBoolean()).isTrue();
        assertThat(field(missing, "access").get("required").asBoolean()).isFalse();
        assertThat(field(missing, "access").get("secret").asBoolean()).isFalse();

        Map<String, Object> form = new LinkedHashMap<>();
        form.put("systemId", "folder:hr-out");
        form.put("profile", "lab");
        form.put("values", Map.of("path", path, "access", "read"));
        form.put("secrets", Map.of());
        Response tested = UiHttp.send(server, "POST", "/api/lab/test", JSON.writeValueAsString(form));
        assertThat(tested.status()).as(tested.body()).isEqualTo(200);
        assertThat(JSON.readTree(tested.body()).get("message").asString()).isEqualTo("Folder OK · read");
        assertThat(tested.body()).doesNotContain(path);

        Response saved = put(server, "lab", "folder:hr-out", Map.of("path", path, "access", "read"), Map.of());
        assertThat(saved.status()).as(saved.body()).isEqualTo(200);
        assertThat(Files.readString(ws.resolve("config/application-lab.yml")))
                .contains("    files:\n      hr-out:\n        path: ", "        access: read\n");
        JsonNode ready = system(lab(server, "lab"), "folder:hr-out");
        assertThat(ready.get("status").asString()).isEqualTo("ready");
        assertThat(field(ready, "path").get("value").asString()).isEqualTo(path);
        JsonNode copy = JSON.readTree(JSON.writeValueAsString(ready));
        ((tools.jackson.databind.node.ObjectNode) copy).remove("fields");
        assertThat(copy.toString()).doesNotContain(path);
    }

    @Test
    @DisplayName("A folder test reports a missing folder without its path; a value the runner cannot bind is refused unsaved")
    void testFolderRefusals() throws IOException {
        Path ws = openWorkspace(server);
        String path = temp.resolve("nowhere").toAbsolutePath().toString();
        Map<String, Object> form = new LinkedHashMap<>();
        form.put("systemId", "folder:hr-in");
        form.put("profile", "lab");
        form.put("values", Map.of("path", path, "access", "write"));
        form.put("secrets", Map.of());

        Response tested = UiHttp.send(server, "POST", "/api/lab/test", JSON.writeValueAsString(form));

        assertThat(tested.status()).as(tested.body()).isEqualTo(200);
        JsonNode result = JSON.readTree(tested.body());
        assertThat(result.get("ok").asBoolean()).isFalse();
        assertThat(result.get("message").asString()).isEqualTo("the test failed: Folder 'hr-in' does not exist");
        assertThat(tested.body()).doesNotContain(path);

        List<String> before = snapshot(ws);
        for (Map.Entry<String, String> bad : Map.of("access", "sometimes", "line-ending", "CR", "header", "maybe",
                "clock-skew", "soon").entrySet()) {
            Response refused = put(server, "lab", "folder:hr-in", Map.of("path", path, bad.getKey(), bad.getValue()),
                    Map.of());
            assertThat(refused.status()).as(refused.body()).isEqualTo(400);
            assertThat(refused.body()).contains("'" + bad.getValue() + "' is not a valid " + bad.getKey());
        }
        assertThat(snapshot(ws)).isEqualTo(before);
    }

    @Test
    @DisplayName("An OAuth REST system saved by the lab panel gets no plain-text password warning")
    void testOAuthSaveLintsClean() throws IOException {
        Path ws = openWorkspace(server);

        Response saved = put(server, "lab", "rest:hr", Map.of("base-url", "https://hr.example.test/api",
                "use-oauth", "true", "oauth-client-name", "hr", "client-id", "workbench",
                "token-uri", "https://idp.example.test/oauth/token"), Map.of("client-secret", "fake-client-secret-6"));

        assertThat(saved.status()).as(saved.body()).isEqualTo(200);
        String written = Files.readString(ws.resolve("config/application-lab.yml"));
        assertThat(written).contains("authorization-grant-type: client_credentials")
                .contains("token-uri: https://idp.example.test/oauth/token");
        assertThat(PlainSecretLint.check(written, PlainSecretLint.FileKind.SETTINGS)).isEmpty();
    }

    @Test
    @DisplayName("The template's own ${…} name is kept when its line is uncommented")
    void testTemplateSecretNameReused() throws IOException {
        Path ws = openWorkspace(server);

        put(server, "lab", "database:sap", Map.of(), Map.of("password", "fake-db-password-5"));

        assertThat(SecretsEnv.read(ws.resolve("secrets.env"))).containsEntry("IDM_TEST_SAP_DB_PASSWORD", "fake-db-password-5");
        assertThat(Files.readString(ws.resolve("config/application-lab.yml")))
                .contains("\n        password: ${IDM_TEST_SAP_DB_PASSWORD}\n");
    }

    @Test
    @DisplayName("Refused saves: a line break in a secret, an unknown system or field, a bad profile; nothing written")
    void testRefusedSaves() throws IOException {
        Path ws = openWorkspace(server);
        List<String> before = snapshot(ws);

        Response newline = put(server, "lab", "ldap", Map.of("url", "ldap://a.test:389"), Map.of("password", "fake\nX=y"));
        assertThat(newline.status()).isEqualTo(400);
        assertThat(JSON.readTree(newline.body()).get("key").asString()).isEqualTo("ui.lab.lineBreak");
        assertThat(newline.body()).doesNotContain("fake");

        assertThat(put(server, "lab", "nosuch", Map.of(), Map.of()).status()).isEqualTo(400);
        Response unknownField = put(server, "lab", "ldap", Map.of("colour", "blue"), Map.of());
        assertThat(JSON.readTree(unknownField.body()).get("key").asString()).isEqualTo("ui.lab.unknownField");
        Response secretAsValue = put(server, "lab", "ldap", Map.of("password", "fake-plain-6"), Map.of());
        assertThat(secretAsValue.status()).isEqualTo(400);
        assertThat(secretAsValue.body()).doesNotContain("fake-plain-6");
        Response badProfile = put(server, "../x", "ldap", Map.of("url", "ldap://a.test:389"), Map.of());
        assertThat(JSON.readTree(badProfile.body()).get("key").asString()).isEqualTo("ui.lab.badProfile");
        assertThat(snapshot(ws)).isEqualTo(before);
    }

    @Test
    @DisplayName("Two profiles save their LDAP passwords independently, under different names")
    void testProfilesKeepTheirOwnSecrets() throws IOException {
        Path ws = openWorkspace(server);
        String labPassword = "fake-lab-password-8";
        String uatPassword = "fake-uat-password-9";

        assertThat(put(server, "lab", "ldap", Map.of("url", "ldap://lab.test:389"), Map.of("password", labPassword))
                .status()).isEqualTo(200);
        assertThat(put(server, "uat", "ldap", Map.of("url", "ldap://uat.test:389"), Map.of("password", uatPassword))
                .status()).isEqualTo(200);

        String labProfile = Files.readString(ws.resolve("config/application-lab.yml"));
        String uatProfile = Files.readString(ws.resolve("config/application-uat.yml"));
        assertThat(labProfile).contains("password: ${IDM_TEST_LDAP_PASSWORD}");
        assertThat(uatProfile).contains("password: ${IDM_TEST_UAT_LDAP_PASSWORD}");
        Map<String, String> secrets = SecretsEnv.read(ws.resolve("secrets.env"));
        // compared without printing the values
        assertThat(labPassword.equals(secrets.get("IDM_TEST_LDAP_PASSWORD"))).isTrue();
        assertThat(uatPassword.equals(secrets.get("IDM_TEST_UAT_LDAP_PASSWORD"))).isTrue();

        // saving again in each profile keeps using its own name
        put(server, "uat", "ldap", Map.of(), Map.of("password", "fake-uat-password-10"));
        Map<String, String> again = SecretsEnv.read(ws.resolve("secrets.env"));
        assertThat(labPassword.equals(again.get("IDM_TEST_LDAP_PASSWORD"))).isTrue();
        assertThat("fake-uat-password-10".equals(again.get("IDM_TEST_UAT_LDAP_PASSWORD"))).isTrue();
        assertThat(again).hasSize(2);
    }

    @Test
    @DisplayName("A secret inherited from application.yml's ${X} is overridden in the profile file; X is left alone")
    void testInheritedSecretOverridden() throws IOException {
        Path ws = openWorkspace(server);
        String sharedText = "idm:\n  test:\n    ldap:\n      url: ldap://shared.test:389\n"
                + "      password: ${IDM_TEST_SHARED_LDAP}\n";
        Files.writeString(ws.resolve("config/application.yml"), sharedText);
        Files.writeString(ws.resolve("secrets.env"), "IDM_TEST_SHARED_LDAP=fake-shared-password-11\n");

        Response saved = put(server, "lab", "ldap", Map.of(), Map.of("password", "fake-lab-password-12"));

        assertThat(saved.status()).as(saved.body()).isEqualTo(200);
        assertThat(Files.readString(ws.resolve("config/application.yml"))).isEqualTo(sharedText);
        assertThat(Files.readString(ws.resolve("config/application-lab.yml")))
                .contains("password: ${IDM_TEST_LAB_SHARED_LDAP}");
        Map<String, String> secrets = SecretsEnv.read(ws.resolve("secrets.env"));
        assertThat("fake-shared-password-11".equals(secrets.get("IDM_TEST_SHARED_LDAP"))).isTrue();
        assertThat("fake-lab-password-12".equals(secrets.get("IDM_TEST_LAB_SHARED_LDAP"))).isTrue();
    }

    @Test
    @DisplayName("A value with ${ and a malformed OAuth client name are refused; nothing is written")
    void testReferencesAndClientNameRefused() throws IOException {
        Path ws = openWorkspace(server);
        List<String> before = snapshot(ws);

        Response plain = put(server, "lab", "ldap", Map.of("url", "${IDM_TEST_OTHER}"), Map.of());
        Response secret = put(server, "lab", "ldap", Map.of(), Map.of("password", "fake-${IDM_TEST_OTHER}"));
        Response client = put(server, "lab", "rest:idm", Map.of("use-oauth", "true", "oauth-client-name", "a.b"), Map.of());
        Response tested = UiHttp.send(server, "POST", "/api/lab/test", JSON.writeValueAsString(
                Map.of("systemId", "ldap", "profile", "lab", "values", Map.of("url", "${IDM_TEST_OTHER}"),
                        "secrets", Map.of())));

        assertThat(JSON.readTree(plain.body()).get("key").asString()).isEqualTo("ui.lab.reference");
        assertThat(JSON.readTree(secret.body()).get("key").asString()).isEqualTo("ui.lab.reference");
        assertThat(secret.body()).doesNotContain("fake-");
        assertThat(JSON.readTree(client.body()).get("key").asString()).isEqualTo("ui.lab.badClientName");
        assertThat(tested.status()).isEqualTo(400);
        assertThat(plain.status()).isEqualTo(400);
        assertThat(client.status()).isEqualTo(400);
        assertThat(snapshot(ws)).isEqualTo(before);
    }

    @Test
    @DisplayName("A profile file that links to application.yml is refused before secrets.env changes")
    void testProfileLinkedToApplicationYml() throws IOException {
        Path ws = openWorkspace(server);
        Path shared = ws.resolve("config/application.yml");
        Files.writeString(shared, "idm:\n  test:\n    ldap:\n      url: ldap://shared.test:389\n");
        Path profile = ws.resolve("config/application-lab.yml");
        Files.delete(profile);
        Files.createSymbolicLink(profile, Path.of("application.yml"));
        List<String> before = snapshot(ws);

        Response saved = put(server, "lab", "ldap", Map.of("user-dn", "cn=tester,o=data"),
                Map.of("password", "fake-lab-password-13"));

        assertThat(saved.status()).isEqualTo(400);
        assertThat(JSON.readTree(saved.body()).get("key").asString()).isEqualTo("ui.lab.cannotEdit");
        assertThat(Files.exists(ws.resolve("secrets.env"))).isFalse();
        assertThat(snapshot(ws)).isEqualTo(before);
    }

    @Test
    @DisplayName("A secrets.env that links outside the workspace is refused; nothing is written anywhere")
    void testSecretsEnvLinkedOutside() throws IOException {
        Path ws = openWorkspace(server);
        Path outside = temp.resolve("outside.env");
        String outsideText = "# not the workspace's\nIDM_TEST_OTHER=fake-outside-14\n";
        Files.writeString(outside, outsideText);
        Files.createSymbolicLink(ws.resolve("secrets.env"), outside);
        List<String> before = snapshot(ws);

        Response saved = put(server, "lab", "ldap", Map.of("url", "ldap://lab.test:389"),
                Map.of("password", "fake-lab-password-15"));

        assertThat(saved.status()).isEqualTo(400);
        assertThat(JSON.readTree(saved.body()).get("key").asString()).isEqualTo("ui.lab.cannotEdit");
        assertThat(saved.body()).doesNotContain("fake-");
        assertThat(Files.readString(outside)).isEqualTo(outsideText);
        assertThat(snapshot(ws)).isEqualTo(before);
    }

    @Test
    @DisplayName("Another profile file that cannot be read counts as using the name: the profile gets its own")
    void testUnreadableOtherProfile() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Path ws = openWorkspace(server);
        Path other = ws.resolve("config/application-uat.yml");
        Files.writeString(other, "idm:\n  test:\n    ldap:\n      password: ${IDM_TEST_LDAP_PASSWORD}\n");
        Files.setPosixFilePermissions(other, PosixFilePermissions.fromString("---------"));
        try {
            assumeFalse(Files.isReadable(other), "running as a user who reads every file (root)");

            Response saved = put(server, "lab", "ldap", Map.of(), Map.of("password", "fake-lab-password-16"));

            assertThat(saved.status()).as(saved.body()).isEqualTo(200);
            assertThat(Files.readString(ws.resolve("config/application-lab.yml")))
                    .contains("password: ${IDM_TEST_LAB_LDAP_PASSWORD}");
            assertThat(SecretsEnv.read(ws.resolve("secrets.env"))).containsOnlyKeys("IDM_TEST_LAB_LDAP_PASSWORD");
        } finally {
            Files.setPosixFilePermissions(other, PosixFilePermissions.fromString("rw-r--r--"));
        }
    }

    @Test
    @DisplayName("A profile file that is not valid YAML is reported, not overwritten")
    void testBrokenProfileFile() throws IOException {
        Path ws = openWorkspace(server);
        Path profile = ws.resolve("config/application-lab.yml");
        Files.writeString(profile, "idm: [\n");

        Response read = UiHttp.get(server, "/api/lab?profile=lab");
        Response save = put(server, "lab", "ldap", Map.of("url", "ldap://a.test:389"), Map.of());

        assertThat(read.status()).isEqualTo(400);
        assertThat(JSON.readTree(read.body()).get("key").asString()).isEqualTo("ui.lab.settingsUnreadable");
        assertThat(save.status()).isEqualTo(400);
        assertThat(Files.readString(profile)).isEqualTo("idm: [\n");
    }

    // --- the default directory ------------------------------------------------------------------

    /** Two named directories, edirectory and ad, in application.yml; {@code more} is added under idm.test. */
    private static String twoDirectories(String more) {
        return "idm:\n  test:\n" + more
                + "    directories:\n"
                + "      edirectory:\n        url: ldap://edir.test:389\n"
                + "      ad:\n        url: ldap://ad.test:389\n";
    }

    private static boolean hasSystem(JsonNode lab, String id) {
        for (JsonNode system : lab.get("systems")) {
            if (system.get("id").asString().equals(id)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> strings(JsonNode array) {
        List<String> all = new ArrayList<>();
        array.forEach(node -> all.add(node.asString()));
        return all;
    }

    private static Response putDefault(String profile, String name, Map<String, String> headers) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        return UiHttp.send(server, "PUT", "/api/lab/default-directory?profile=" + profile,
                JSON.writeValueAsString(body), headers);
    }

    @Test
    @DisplayName("Steps without directory: and two directories with no default ask for a default, not the old Directory")
    void testAmbiguousDefaultDirectory() throws IOException {
        Path ws = openWorkspace(server);
        Files.writeString(ws.resolve("config/application.yml"), twoDirectories(""));

        JsonNode view = lab(server, "lab");

        assertThat(hasSystem(view, "ldap")).as(view.toString()).isFalse();
        JsonNode choice = view.get("defaultDirectory");
        assertThat(choice.isObject()).as(view.toString()).isTrue();
        assertThat(strings(choice.get("usedByScenarios"))).containsExactly("example.yaml");
        assertThat(strings(choice.get("choices"))).containsExactly("ad", "edirectory");
        assertThat(choice.get("value").isNull()).isTrue();
        assertThat(choice.get("source").isNull()).isTrue();
        assertThat(choice.get("state").asString()).isEqualTo("missing");
        assertThat(system(view, "directory:ad").get("usedByScenarios").size()).isZero();
        assertThat(system(view, "directory:edirectory").get("usedByScenarios").size()).isZero();
    }

    @Test
    @DisplayName("A default-directory that names no configured directory is reported as invalid, with its value")
    void testInvalidDefaultDirectory() throws IOException {
        Path ws = openWorkspace(server);
        Files.writeString(ws.resolve("config/application.yml"), twoDirectories("    default-directory: nope\n"));

        JsonNode view = lab(server, "lab");

        assertThat(hasSystem(view, "ldap")).as(view.toString()).isFalse();
        JsonNode choice = view.get("defaultDirectory");
        assertThat(choice.isObject()).as(view.toString()).isTrue();
        assertThat(choice.get("state").asString()).isEqualTo("invalid");
        assertThat(choice.get("value").asString()).isEqualTo("nope");
        assertThat(choice.get("source").asString()).isEqualTo("application.yml");
        assertThat(strings(choice.get("choices"))).containsExactly("ad", "edirectory");
        assertThat(strings(choice.get("usedByScenarios"))).containsExactly("example.yaml");
    }

    @Test
    @DisplayName("An invalid default-directory is reported even when every ldap.* step names its directory, as a run refuses it")
    void testInvalidDefaultWithNamedSteps() throws IOException {
        Path ws = openWorkspace(server);
        Path example = ws.resolve("scenarios/example.yaml");
        String named = Files.readString(example).replaceAll("(?m)^(  - ldap\\.\\w+:\n)", "$1      directory: edirectory\n");
        assertThat(named).contains("  - ldap.create:\n      directory: edirectory\n",
                "  - ldap.delete:\n      directory: edirectory\n");
        Files.writeString(example, named);
        Files.writeString(ws.resolve("config/application-lab.yml"), "idm:\n  test:\n    default-directory: nope\n");
        Files.writeString(ws.resolve("config/application.yml"), twoDirectories(""));

        JsonNode view = lab(server, "lab");

        JsonNode choice = view.get("defaultDirectory");
        assertThat(choice.isObject()).as(view.toString()).isTrue();
        assertThat(choice.get("state").asString()).isEqualTo("invalid");
        assertThat(choice.get("value").asString()).isEqualTo("nope");
        assertThat(choice.get("source").asString()).isEqualTo("profile");
        assertThat(strings(choice.get("choices"))).containsExactly("ad", "edirectory");
        assertThat(strings(choice.get("usedByScenarios"))).containsExactly("example.yaml");
        assertThat(strings(system(view, "directory:edirectory").get("usedByScenarios"))).containsExactly("example.yaml");

        Files.writeString(ws.resolve("config/application-lab.yml"), "idm:\n  test:\n    default-directory: ad\n");
        assertThat(lab(server, "lab").get("defaultDirectory").isNull()).isTrue();
    }

    @Test
    @DisplayName("A default-directory from the environment says so, and saving over it is refused")
    void testDefaultDirectoryFromEnvironment() throws Exception {
        try (UiServer withEnv = UiCommand.start(0, Locale.ENGLISH, null, Map.of("IDM_TEST_DEFAULTDIRECTORY", "nope"))) {
            Path ws = openWorkspace(withEnv);
            Files.writeString(ws.resolve("config/application.yml"), twoDirectories(""));
            List<String> before = snapshot(ws);

            JsonNode choice = lab(withEnv, "lab").get("defaultDirectory");
            assertThat(choice.get("state").asString()).isEqualTo("invalid");
            assertThat(choice.get("value").asString()).isEqualTo("nope");
            assertThat(choice.get("source").asString()).isEqualTo("environment");

            Response saved = UiHttp.send(withEnv, "PUT", "/api/lab/default-directory?profile=lab",
                    JSON.writeValueAsString(Map.of("name", "edirectory")));
            assertThat(saved.status()).as(saved.body()).isEqualTo(400);
            assertThat(JSON.readTree(saved.body()).get("key").asString()).isEqualTo("ui.lab.fromEnvironment");
            assertThat(saved.body()).contains("IDM_TEST_DEFAULTDIRECTORY");
            assertThat(snapshot(ws)).isEqualTo(before);
        }
    }

    @Test
    @DisplayName("An invalid default-directory is reported even when no scenario has an ldap.* step, as every run fails to start")
    void testInvalidDefaultWithoutLdapSteps() throws IOException {
        Path ws = openWorkspace(server);
        Files.delete(ws.resolve("scenarios/example.yaml"));
        Files.writeString(ws.resolve("config/application.yml"), twoDirectories("    default-directory: nope\n"));

        JsonNode view = lab(server, "lab");

        JsonNode choice = view.get("defaultDirectory");
        assertThat(choice.isObject()).as(view.toString()).isTrue();
        assertThat(choice.get("state").asString()).isEqualTo("invalid");
        assertThat(choice.get("value").asString()).isEqualTo("nope");
        assertThat(strings(choice.get("choices"))).containsExactly("ad", "edirectory");
        assertThat(choice.get("usedByScenarios").size()).isZero();
    }

    @Test
    @DisplayName("A profile default-directory that is a ${VAR} reference set by the environment cannot be saved over")
    void testDefaultDirectoryReferenceFromEnvironment() throws Exception {
        try (UiServer withEnv = UiCommand.start(0, Locale.ENGLISH, null, Map.of("IDM_FAKE_DEFAULT_DIR", "nope"))) {
            Path ws = openWorkspace(withEnv);
            Files.writeString(ws.resolve("config/application.yml"), twoDirectories(""));
            Files.writeString(ws.resolve("config/application-lab.yml"),
                    "idm:\n  test:\n    default-directory: ${IDM_FAKE_DEFAULT_DIR}\n");
            List<String> before = snapshot(ws);

            JsonNode choice = lab(withEnv, "lab").get("defaultDirectory");
            assertThat(choice.get("source").asString()).isEqualTo("environment");

            Response saved = UiHttp.send(withEnv, "PUT", "/api/lab/default-directory?profile=lab",
                    JSON.writeValueAsString(Map.of("name", "edirectory")));
            assertThat(saved.status()).as(saved.body()).isEqualTo(400);
            assertThat(JSON.readTree(saved.body()).get("key").asString()).isEqualTo("ui.lab.fromEnvironment");
            assertThat(saved.body()).contains("IDM_FAKE_DEFAULT_DIR");
            assertThat(snapshot(ws)).isEqualTo(before);
        }
    }

    @Test
    @DisplayName("A default that resolves (one directory, the old block's URL, a valid default) asks for nothing new")
    void testResolvableDefaultUnchanged() throws IOException {
        Path ws = openWorkspace(server);
        Path shared = ws.resolve("config/application.yml");

        JsonNode fresh = lab(server, "lab");
        assertThat(fresh.get("defaultDirectory").isNull()).as(fresh.toString()).isTrue();
        assertThat(strings(system(fresh, "ldap").get("usedByScenarios"))).containsExactly("example.yaml");

        Files.writeString(shared, "idm:\n  test:\n    directories:\n      edirectory:\n        url: ldap://edir.test:389\n");
        JsonNode one = lab(server, "lab");
        assertThat(one.get("defaultDirectory").isNull()).as(one.toString()).isTrue();
        assertThat(strings(system(one, "directory:edirectory").get("usedByScenarios"))).containsExactly("example.yaml");
        assertThat(hasSystem(one, "ldap")).isFalse();

        Files.writeString(shared, twoDirectories("    ldap:\n      url: ldap://old.test:389\n"));
        JsonNode legacy = lab(server, "lab");
        assertThat(legacy.get("defaultDirectory").isNull()).as(legacy.toString()).isTrue();
        assertThat(strings(system(legacy, "ldap").get("usedByScenarios"))).containsExactly("example.yaml");
        assertThat(system(legacy, "directory:ad").get("usedByScenarios").size()).isZero();

        Files.writeString(shared, twoDirectories("    default-directory: ad\n"));
        JsonNode chosen = lab(server, "lab");
        assertThat(chosen.get("defaultDirectory").isNull()).as(chosen.toString()).isTrue();
        assertThat(strings(system(chosen, "directory:ad").get("usedByScenarios"))).containsExactly("example.yaml");
        assertThat(system(chosen, "directory:edirectory").get("usedByScenarios").size()).isZero();
        assertThat(hasSystem(chosen, "ldap")).isFalse();
    }

    @Test
    @DisplayName("Saving the default directory uncomments the template's line in the profile file and nothing else")
    void testSaveDefaultDirectory() throws IOException {
        Path ws = openWorkspace(server);
        Path shared = ws.resolve("config/application.yml");
        String sharedText = twoDirectories("");
        Files.writeString(shared, sharedText);
        Path profile = ws.resolve("config/application-lab.yml");
        String template = Files.readString(profile);
        assertThat(template).contains("# idm:\n#   test:\n", "\n#     default-directory: edirectory\n");

        Response saved = putDefault("lab", "edirectory", Map.of());

        assertThat(saved.status()).as(saved.body()).isEqualTo(200);
        String expected = template.replace("# idm:\n#   test:\n", "idm:\n  test:\n")
                .replace("\n#     default-directory: edirectory\n", "\n    default-directory: edirectory\n");
        assertThat(Files.readString(profile)).isEqualTo(expected);
        assertThat(Files.readString(shared)).isEqualTo(sharedText);
        assertThat(Files.exists(ws.resolve("secrets.env"))).isFalse();
        JsonNode view = JSON.readTree(saved.body());
        assertThat(view.get("defaultDirectory").isNull()).as(saved.body()).isTrue();
        assertThat(strings(system(view, "directory:edirectory").get("usedByScenarios"))).containsExactly("example.yaml");
        assertThat(hasSystem(view, "ldap")).isFalse();
        assertThat(lab(server, "lab").get("defaultDirectory").isNull()).isTrue();
    }

    @Test
    @DisplayName("Saving a default directory that is not one of the choices is refused, in English and Spanish")
    void testBadDefaultDirectory() throws IOException {
        Path ws = openWorkspace(server);
        Files.writeString(ws.resolve("config/application.yml"), twoDirectories(""));
        List<String> before = snapshot(ws);

        Response english = putDefault("lab", "nope", Map.of());
        Response spanish = putDefault("lab", "nope", Map.of("Accept-Language", "es"));
        Response none = putDefault("lab", null, Map.of());

        assertThat(english.status()).as(english.body()).isEqualTo(400);
        JsonNode en = JSON.readTree(english.body());
        assertThat(en.get("key").asString()).isEqualTo("ui.lab.badDefaultDirectory");
        assertThat(en.get("message").asString())
                .isEqualTo("'nope' is not one of the configured directories. Choose one of: [ad, edirectory]");
        assertThat(spanish.status()).isEqualTo(400);
        JsonNode es = JSON.readTree(spanish.body());
        assertThat(es.get("key").asString()).isEqualTo("ui.lab.badDefaultDirectory");
        assertThat(es.get("message").asString())
                .isEqualTo("'nope' no es ninguno de los directorios configurados. Elija uno de: [ad, edirectory]");
        assertThat(none.status()).isEqualTo(400);
        assertThat(JSON.readTree(none.body()).get("key").asString()).isEqualTo("ui.lab.badDefaultDirectory");
        assertThat(snapshot(ws)).isEqualTo(before);
    }

    @Test
    @DisplayName("Without a workspace the lab API answers 400 ui.workspace.none")
    void testNoWorkspace() throws Exception {
        try (UiServer bare = UiCommand.start(0, Locale.ENGLISH, null, Map.of())) {
            Response response = UiHttp.get(bare, "/api/lab?profile=lab");
            assertThat(response.status()).isEqualTo(400);
            assertThat(JSON.readTree(response.body()).get("key").asString()).isEqualTo("ui.workspace.none");
        }
    }

    @Test
    @DisplayName("A directory's form offers its type, saves active-directory, and refuses an unknown one (ITF-33)")
    void testDirectoryFormOffersType() throws IOException {
        Path ws = openWorkspace(server);

        JsonNode template = lab(server, "lab").get("templates").get("ldap");
        List<String> keys = new java.util.ArrayList<>();
        template.forEach(field -> keys.add(field.get("key").asString()));
        assertThat(keys).contains("type");

        Response saved = put(server, "lab", "directory:ad", Map.of("url", "ldaps://dc01.corp.example:636",
                "type", "active-directory"), Map.of());
        assertThat(saved.status()).as(saved.body()).isEqualTo(200);
        assertThat(Files.readString(ws.resolve("config/application-lab.yml"))).contains("type: active-directory");

        Response cleared = put(server, "lab", "directory:ad", Map.of("url", "ldaps://dc01.corp.example:636",
                "type", ""), Map.of());
        assertThat(cleared.status()).as(cleared.body()).isEqualTo(200);
        // Cleared like any field (an empty value), which the runner reads as plain LDAP.
        assertThat(Files.readString(ws.resolve("config/application-lab.yml"))).doesNotContain("active-directory");

        List<String> before = snapshot(ws);
        Response refused = put(server, "lab", "directory:ad", Map.of("url", "ldaps://dc01.corp.example:636",
                "type", "openldap"), Map.of());
        assertThat(refused.status()).as(refused.body()).isEqualTo(400);
        assertThat(refused.body()).contains("'openldap' is not a valid type");
        assertThat(snapshot(ws)).isEqualTo(before);
    }
}
