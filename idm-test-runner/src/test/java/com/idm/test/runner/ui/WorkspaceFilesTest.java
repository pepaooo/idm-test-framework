package com.idm.test.runner.ui;

import com.idm.test.runner.ui.WorkspaceFiles.ChangedException;
import com.idm.test.runner.ui.WorkspaceFiles.FileException;
import com.idm.test.runner.ui.WorkspaceFiles.Node;
import com.idm.test.runner.ui.WorkspaceFiles.Problem;
import com.idm.test.runner.ui.WorkspaceFiles.Upload;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The workspace's files as the workbench reads, saves and adds them, on a temp folder. */
@DisplayName("Workbench workspace files")
class WorkspaceFilesTest {

    @TempDir
    Path temp;
    private Path ws;
    private WorkspaceFiles files;

    @BeforeEach
    void workspace() throws IOException {
        ws = Files.createDirectories(temp.resolve("ws"));
        Files.createDirectories(ws.resolve("scenarios/sub"));
        Files.createDirectories(ws.resolve("config"));
        Files.writeString(ws.resolve("scenarios/a.yaml"), "name: a\n");
        files = new WorkspaceFiles(ws);
    }

    // --- read and save -------------------------------------------------------------------------

    @Test
    @DisplayName("Read gives the content and the SHA-256 of the bytes as version")
    void testRead() throws Exception {
        WorkspaceFiles.Content content = files.read("scenarios/a.yaml");
        assertThat(content.content()).isEqualTo("name: a\n");
        assertThat(content.version()).isEqualTo(WorkspaceFiles.version("name: a\n".getBytes(StandardCharsets.UTF_8)))
                .hasSize(64);
    }

    @Test
    @DisplayName("A save with the version read writes the content and returns the new version")
    void testSave() throws Exception {
        String version = files.read("scenarios/a.yaml").version();
        String next = files.save("scenarios/a.yaml", "name: b\n", version);
        assertThat(Files.readString(ws.resolve("scenarios/a.yaml"))).isEqualTo("name: b\n");
        assertThat(next).isEqualTo(files.read("scenarios/a.yaml").version()).isNotEqualTo(version);
        try (Stream<Path> left = Files.list(ws.resolve("scenarios"))) {
            assertThat(left.map(p -> p.getFileName().toString())).as("no temp file left").containsExactlyInAnyOrder("a.yaml", "sub");
        }
    }

    @Test
    @DisplayName("A save with an old version is refused with the current version, and the file is unchanged")
    void testStaleVersionRejected() throws Exception {
        String old = files.read("scenarios/a.yaml").version();
        Files.writeString(ws.resolve("scenarios/a.yaml"), "name: changed elsewhere\n");
        String current = WorkspaceFiles.version("name: changed elsewhere\n".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> files.save("scenarios/a.yaml", "name: mine\n", old))
                .isInstanceOfSatisfying(ChangedException.class, e -> assertThat(e.currentVersion()).isEqualTo(current));
        assertThat(Files.readString(ws.resolve("scenarios/a.yaml"))).isEqualTo("name: changed elsewhere\n");
    }

    @Test
    @DisplayName("CRLF line endings and a BOM round-trip byte for byte")
    void testSaveKeepsLineEndings() throws Exception {
        String content = "\uFEFFname: crlf\r\nsteps: []\r\n";
        files.save("scenarios/a.yaml", content, files.read("scenarios/a.yaml").version());
        byte[] expected = content.getBytes(StandardCharsets.UTF_8);
        assertThat(Files.readAllBytes(ws.resolve("scenarios/a.yaml"))).isEqualTo(expected)
                .startsWith((byte) 0xEF, (byte) 0xBB, (byte) 0xBF);
        assertThat(files.read("scenarios/a.yaml").content()).isEqualTo(content);
    }

    @Test
    @DisplayName("A save keeps the file's permissions")
    void testSaveKeepsPermissions() throws Exception {
        Assumptions.assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Set<PosixFilePermission> perms = PosixFilePermissions.fromString("rw-r--r--");
        Files.setPosixFilePermissions(ws.resolve("scenarios/a.yaml"), perms);
        files.save("scenarios/a.yaml", "x: 1\n", files.read("scenarios/a.yaml").version());
        assertThat(Files.getPosixFilePermissions(ws.resolve("scenarios/a.yaml"))).isEqualTo(perms);
    }

    @Test
    @DisplayName("Two simultaneous saves with the same version: exactly one succeeds")
    void testConcurrentSavesSerialized() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            for (int round = 0; round < 25; round++) {
                String version = files.read("scenarios/a.yaml").version();
                CountDownLatch go = new CountDownLatch(1);
                List<Future<String>> results = new ArrayList<>();
                for (int i = 0; i < 8; i++) {
                    String content = "round: " + round + "\nwriter: " + i + "\n";
                    Callable<String> save = () -> {
                        go.await();
                        try {
                            return files.save("scenarios/a.yaml", content, version);
                        } catch (ChangedException e) {
                            return null;
                        }
                    };
                    results.add(pool.submit(save));
                }
                go.countDown();
                int won = 0;
                for (Future<String> result : results) {
                    if (result.get() != null) {
                        won++;
                    }
                }
                assertThat(won).as("round " + round).isEqualTo(1);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("Save does not create files; a missing version is refused")
    void testSaveNeedsExistingFileAndVersion() {
        assertProblem(() -> files.save("scenarios/new.yaml", "x: 1\n", "abc"), Problem.NOT_FOUND);
        assertThat(ws.resolve("scenarios/new.yaml")).doesNotExist();
        assertThatThrownBy(() -> files.save("scenarios/a.yaml", "x: 1\n", null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Files over 2 MB and files that are not UTF-8 are not read")
    void testReadLimits() throws Exception {
        Files.write(ws.resolve("scenarios/big.yaml"), new byte[WorkspaceFiles.MAX_BYTES + 1]);
        assertProblem(() -> files.read("scenarios/big.yaml"), Problem.TOO_LARGE);
        Files.write(ws.resolve("scenarios/exact.yaml"), "a".repeat(WorkspaceFiles.MAX_BYTES).getBytes(StandardCharsets.UTF_8));
        assertThat(files.read("scenarios/exact.yaml").content()).hasSize(WorkspaceFiles.MAX_BYTES);
        Files.write(ws.resolve("scenarios/latin1.yaml"), new byte[] {'a', ':', ' ', (byte) 0xF1, '\n'});
        assertProblem(() -> files.read("scenarios/latin1.yaml"), Problem.NOT_TEXT);
        assertProblem(() -> files.read("scenarios/missing.yaml"), Problem.NOT_FOUND);
        assertProblem(() -> files.read("scenarios/sub"), Problem.NOT_FOUND);
    }

    // --- paths ----------------------------------------------------------------------------------

    @Test
    @DisplayName("Paths that are absolute, climb out, hold NUL or name .git are refused")
    void testBadPaths() throws Exception {
        Files.writeString(temp.resolve("outside.yaml"), "secret: no\n");
        for (String path : new String[] {"../outside.yaml", "scenarios/../../outside.yaml", "/etc/hosts",
                ws.resolve("scenarios/a.yaml").toString(), "", "scenarios//a.yaml", "./scenarios/a.yaml",
                "scenarios\\a.yaml", "scenarios/a\0.yaml", "C:/x.yaml", ".git/config", ".GIT/HEAD"}) {
            assertProblem(() -> files.read(path), Problem.BAD_PATH);
        }
        assertProblem(() -> files.read(null), Problem.BAD_PATH);
    }

    @Test
    @DisplayName("A symbolic link that leads out of the workspace is refused, for reading and saving")
    void testSymlinkOutRefused() throws Exception {
        Path outside = Files.createDirectories(temp.resolve("outside"));
        Files.writeString(outside.resolve("x.yaml"), "x: 1\n");
        try {
            Files.createSymbolicLink(ws.resolve("scenarios/out"), outside);
            Files.createSymbolicLink(ws.resolve("scenarios/link.yaml"), outside.resolve("x.yaml"));
        } catch (UnsupportedOperationException | IOException e) {
            Assumptions.abort("no symbolic links here");
        }
        assertProblem(() -> files.read("scenarios/out/x.yaml"), Problem.BAD_PATH);
        assertProblem(() -> files.read("scenarios/link.yaml"), Problem.BAD_PATH);
        String version = WorkspaceFiles.version("x: 1\n".getBytes(StandardCharsets.UTF_8));
        assertProblem(() -> files.save("scenarios/link.yaml", "x: 2\n", version), Problem.BAD_PATH);
        assertThat(Files.readString(outside.resolve("x.yaml"))).isEqualTo("x: 1\n");
    }

    @Test
    @DisplayName("A symbolic link inside the workspace is followed, and a save keeps the link")
    void testSymlinkInsideFollowed() throws Exception {
        try {
            Files.createSymbolicLink(ws.resolve("scenarios/alias.yaml"), ws.resolve("scenarios/a.yaml"));
        } catch (UnsupportedOperationException | IOException e) {
            Assumptions.abort("no symbolic links here");
        }
        files.save("scenarios/alias.yaml", "name: via alias\n", files.read("scenarios/alias.yaml").version());
        assertThat(Files.isSymbolicLink(ws.resolve("scenarios/alias.yaml"))).isTrue();
        assertThat(Files.readString(ws.resolve("scenarios/a.yaml"))).isEqualTo("name: via alias\n");
    }

    @Test
    @DisplayName("secrets.env, in any folder and any case, or behind a link, is never read or saved")
    void testSecretsRefused() throws Exception {
        Files.writeString(ws.resolve("secrets.env"), "IDM_TEST_X=fake-value\n");
        Files.writeString(ws.resolve("config/Secrets.ENV"), "IDM_TEST_X=fake-value\n");
        assertProblem(() -> files.read("secrets.env"), Problem.SECRETS);
        assertProblem(() -> files.read("config/Secrets.ENV"), Problem.SECRETS);
        assertProblem(() -> files.read("scenarios/secrets.env"), Problem.SECRETS);
        assertProblem(() -> files.save("secrets.env", "", "x"), Problem.SECRETS);
        try {
            Files.createSymbolicLink(ws.resolve("scenarios/env.yaml"), ws.resolve("secrets.env"));
        } catch (UnsupportedOperationException | IOException e) {
            return;
        }
        assertProblem(() -> files.read("scenarios/env.yaml"), Problem.SECRETS);
    }

    // --- add ------------------------------------------------------------------------------------

    @Test
    @DisplayName("Add copies into scenarios/ and never overwrites: name (2).yaml, name (3).yaml")
    void testAddNeverOverwrites() throws Exception {
        List<String> added = files.add(List.of(upload("a.yaml", "first\n")));
        assertThat(added).containsExactly("scenarios/a (2).yaml");
        added = files.add(List.of(upload("a.yaml", "second\n"), upload("new.yml", "n: 1\n")));
        assertThat(added).containsExactly("scenarios/a (3).yaml", "scenarios/new.yml");
        assertThat(Files.readString(ws.resolve("scenarios/a.yaml"))).isEqualTo("name: a\n");
        assertThat(Files.readString(ws.resolve("scenarios/a (2).yaml"))).isEqualTo("first\n");
        assertThat(Files.readString(ws.resolve("scenarios/a (3).yaml"))).isEqualTo("second\n");
    }

    @Test
    @DisplayName("Add keeps only the file's base name and refuses what is not a YAML file")
    void testAddSanitizes() throws Exception {
        assertThat(files.add(List.of(upload("../../evil.yaml", "e: 1\n")))).containsExactly("scenarios/evil.yaml");
        assertThat(files.add(List.of(upload("C:\\Users\\me\\win.YAML", "w: 1\n")))).containsExactly("scenarios/win.yaml");
        assertThat(files.add(List.of(upload("..hidden.yaml", "h: 1\n")))).containsExactly("scenarios/hidden.yaml");
        assertThat(files.add(List.of(upload("report#1.yaml", "r: 1\n")))).as("# selects a test case")
                .containsExactly("scenarios/report_1.yaml");
        assertThat(temp.resolve("evil.yaml")).doesNotExist();
        assertProblem(() -> files.add(List.of(upload("notes.txt", "x"))), Problem.NOT_YAML);
        assertProblem(() -> files.add(List.of(upload("secrets.env", "x"))), Problem.NOT_YAML);
        assertProblem(() -> files.add(List.of(upload(".yaml", "x"))), Problem.BAD_PATH);
        assertProblem(() -> files.add(List.of(upload("ok.yaml", "x"), upload("bad.txt", "x"))), Problem.NOT_YAML);
        assertThat(ws.resolve("scenarios/ok.yaml")).as("nothing is added when one file is refused").doesNotExist();
        assertProblem(() -> files.add(List.of(new Upload("big.yaml", new byte[WorkspaceFiles.MAX_BYTES + 1]))),
                Problem.TOO_LARGE);
        assertProblem(() -> files.add(List.of(new Upload("latin.yaml", new byte[] {(byte) 0xF1}))), Problem.NOT_TEXT);
    }

    // --- create ---------------------------------------------------------------------------------

    @Test
    @DisplayName("Create writes a new scenario exactly as sent, in scenarios/ or a folder under it")
    void testCreateScenario() throws Exception {
        String content = "﻿name: new\r\ndescription: café\r\n";
        WorkspaceFiles.Content created = files.createScenario("scenarios/sub/new.yaml", content);
        assertThat(Files.readAllBytes(ws.resolve("scenarios/sub/new.yaml")))
                .isEqualTo(content.getBytes(StandardCharsets.UTF_8));
        assertThat(created.content()).isEqualTo(content);
        assertThat(created.version()).isEqualTo(files.read("scenarios/sub/new.yaml").version());
        files.createScenario("scenarios/top.yml", "name: top\n");
        assertThat(Files.readString(ws.resolve("scenarios/top.yml"))).isEqualTo("name: top\n");
        assertThat(child(child(files.tree(), "scenarios"), "scenarios/top.yml").kind()).isEqualTo("scenario");
        // close to a Windows device name, but not one
        for (String name : new String[] {"console", "com10", "con-x", "lpt0", "my con", "a.b"}) {
            files.createScenario("scenarios/" + name + ".yaml", "name: x\n");
            assertThat(ws.resolve("scenarios/" + name + ".yaml")).exists();
        }
    }

    @Test
    @DisplayName("A failed write whose clean-up also fails keeps the write error, with the clean-up's attached")
    void testFailedWriteKeepsItsError() throws Exception {
        Path notEmpty = Files.createDirectories(temp.resolve("left/inside"));
        IOException write = new IOException("disk full");

        IOException thrown = WorkspaceFiles.removeHalfWritten(notEmpty.getParent(), write);

        assertThat(thrown).isSameAs(write);
        assertThat(thrown.getSuppressed()).hasSize(1);
        assertThat(thrown.getSuppressed()[0]).isInstanceOf(java.nio.file.DirectoryNotEmptyException.class);
        Path half = Files.writeString(temp.resolve("half.yaml"), "na");
        assertThat(WorkspaceFiles.removeHalfWritten(half, write)).isSameAs(write);
        assertThat(half).doesNotExist();
    }

    @Test
    @DisplayName("Create never overwrites: an existing name, and 8 creates of one name at once, give EXISTS")
    void testCreateNeverOverwrites() throws Exception {
        assertProblem(() -> files.createScenario("scenarios/a.yaml", "name: other\n"), Problem.EXISTS);
        assertThat(Files.readString(ws.resolve("scenarios/a.yaml"))).isEqualTo("name: a\n");
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            for (int round = 0; round < 10; round++) {
                String path = "scenarios/race-" + round + ".yaml";
                CountDownLatch go = new CountDownLatch(1);
                List<Future<String>> results = new ArrayList<>();
                for (int i = 0; i < 8; i++) {
                    String content = "round: " + round + "\nwriter: " + i + "\n";
                    Callable<String> create = () -> {
                        go.await();
                        try {
                            files.createScenario(path, content);
                            return content;
                        } catch (FileException e) {
                            assertThat(e.problem()).isEqualTo(Problem.EXISTS);
                            return null;
                        }
                    };
                    results.add(pool.submit(create));
                }
                go.countDown();
                List<String> winners = new ArrayList<>();
                for (Future<String> result : results) {
                    if (result.get() != null) {
                        winners.add(result.get());
                    }
                }
                assertThat(winners).as("round " + round).hasSize(1);
                assertThat(Files.readString(ws.resolve(path))).isEqualTo(winners.getFirst());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("Create refuses bad names and paths outside scenarios/, writing nothing")
    void testCreateRefusals() throws Exception {
        List<String> before = listing();
        for (String path : new String[] {"scenarios/", "scenarios/.yaml", "scenarios/a:b.yaml", "scenarios/a\\b.yaml",
                "scenarios/a..b.yaml", "scenarios/.hidden.yaml", "scenarios/con.yaml", "scenarios/CON.yml",
                "scenarios/prn.yaml", "scenarios/aux.yaml", "scenarios/nul.yaml", "scenarios/com1.yaml",
                "scenarios/Com9.yaml", "scenarios/lpt1.yaml", "scenarios/LPT9.yaml", "scenarios/con.backup.yaml",
                "scenarios/a*b.yaml", "scenarios/a?b.yaml", "scenarios/a\"b.yaml", "scenarios/a<b.yaml",
                "scenarios/a>b.yaml", "scenarios/a|b.yaml", "scenarios/a .yaml", "scenarios/a..yaml",
                "scenarios/a.b..yaml", "scenarios/a#b.yaml"}) {
            assertProblem(() -> files.createScenario(path, "x: 1\n"), Problem.BAD_NAME);
        }
        for (String path : new String[] {"../x.yaml", "scenarios/../config/a.yaml", "config/a.yaml", "a.yaml",
                "scenarios/secrets.env", "scenarios/notes.txt", "scenarios/b", "scenarios/missing/b.yaml",
                "scenarios/sub", "/tmp/x.yaml", "scenarios//b.yaml", ""}) {
            assertProblem(() -> files.createScenario(path, "x: 1\n"), Problem.BAD_PATH);
        }
        assertProblem(() -> files.createScenario(null, "x: 1\n"), Problem.BAD_PATH);
        assertProblem(() -> files.createScenario("scenarios/big.yaml", "a".repeat(WorkspaceFiles.MAX_BYTES + 1)),
                Problem.TOO_LARGE);
        assertThatThrownBy(() -> files.createScenario("scenarios/b.yaml", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(listing()).isEqualTo(before);
        assertThat(temp.resolve("x.yaml")).doesNotExist();
        // a folder whose name holds '#' (made outside the workbench): a scenario there could not load
        Files.createDirectories(ws.resolve("scenarios/x#y"));
        assertProblem(() -> files.createScenario("scenarios/x#y/new.yaml", "x: 1\n"), Problem.BAD_NAME);
        assertThat(ws.resolve("scenarios/x#y/new.yaml")).doesNotExist();
    }

    private List<String> listing() throws IOException {
        try (Stream<Path> walk = Files.walk(temp)) {
            return walk.map(p -> temp.relativize(p).toString()).sorted().toList();
        }
    }

    // --- tree -----------------------------------------------------------------------------------

    @Test
    @DisplayName("The tree shows scenarios/, config/ and top-level files, with kinds, and skips the rest")
    void testTree() throws Exception {
        Files.writeString(ws.resolve("scenarios/sub/b.yml"), "name: b\n");
        Files.writeString(ws.resolve("scenarios/sub/notes.txt"), "n\n");
        Files.writeString(ws.resolve("scenarios/.draft.yaml"), "d\n");
        Files.writeString(ws.resolve("config/application-lab.yml"), "x: 1\n");
        Files.writeString(ws.resolve("secrets.env"), "IDM_TEST_X=fake-value\n");
        Files.writeString(ws.resolve("README.md"), "r\n");
        Files.writeString(ws.resolve(".gitignore"), "reports/\n");
        Files.createDirectories(ws.resolve(".git/objects"));
        Files.createDirectories(ws.resolve("reports/20261019-120000-lab"));
        Files.createDirectories(ws.resolve("drivers"));

        Node root = files.tree();

        assertThat(root.dir()).isTrue();
        assertThat(root.path()).isEmpty();
        assertThat(root.children()).extracting(Node::path)
                .containsExactly("config", "scenarios", "README.md", "secrets.env");
        Node scenarios = child(root, "scenarios");
        assertThat(scenarios.children()).extracting(Node::path)
                .containsExactly("scenarios/sub", "scenarios/a.yaml");
        Node sub = child(scenarios, "scenarios/sub");
        assertThat(sub.children()).extracting(Node::path, Node::kind)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("scenarios/sub/b.yml", "scenario"),
                        org.assertj.core.groups.Tuple.tuple("scenarios/sub/notes.txt", "other"));
        assertThat(child(child(root, "config"), "config/application-lab.yml").kind()).isEqualTo("config");
        assertThat(child(root, "secrets.env").kind()).isEqualTo("secrets");
        assertThat(child(root, "README.md").kind()).isEqualTo("other");
        assertThat(child(root, "README.md").children()).isNull();
    }

    @Test
    @DisplayName("The tree lists functions/: library files as kind function, the JARs of lib/ as kind jar")
    void testTreeListsFunctions() throws Exception {
        Files.createDirectories(ws.resolve("functions/hr"));
        Files.createDirectories(ws.resolve("functions/lib"));
        Files.writeString(ws.resolve("functions/naming.js"), "function a() {}\n");
        Files.writeString(ws.resolve("functions/hr/ids.js"), "function b() {}\n");
        Files.writeString(ws.resolve("functions/README.md"), "r\n");
        Files.write(ws.resolve("functions/lib/acme-idgen.jar"), new byte[] {'P', 'K', 3, 4});
        Files.writeString(ws.resolve("functions/lib/helper.js"), "function c() {}\n");
        Files.writeString(ws.resolve("functions/.draft.js"), "x\n");

        Node root = files.tree();

        assertThat(root.children()).extracting(Node::path).containsExactly("config", "functions", "scenarios");
        Node functions = child(root, "functions");
        assertThat(functions.children()).extracting(Node::path, Node::kind)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("functions/hr", null),
                        org.assertj.core.groups.Tuple.tuple("functions/lib", null),
                        org.assertj.core.groups.Tuple.tuple("functions/naming.js", "function"),
                        org.assertj.core.groups.Tuple.tuple("functions/README.md", "other"));
        assertThat(child(child(functions, "functions/hr"), "functions/hr/ids.js").kind()).isEqualTo("function");
        assertThat(child(child(functions, "functions/lib"), "functions/lib/acme-idgen.jar").kind()).isEqualTo("jar");
        assertThat(child(child(functions, "functions/lib"), "functions/lib/helper.js").kind()).isEqualTo("function");
    }

    @Test
    @DisplayName("A library file is saved with the version check: a stale version is refused, the file kept")
    void testFunctionFileSaveIsVersioned() throws Exception {
        Files.createDirectories(ws.resolve("functions"));
        Files.writeString(ws.resolve("functions/naming.js"), "function a() {}\n");
        String version = files.read("functions/naming.js").version();
        String next = files.save("functions/naming.js", "function a() { return 1; }\n", version);
        assertThat(Files.readString(ws.resolve("functions/naming.js"))).isEqualTo("function a() { return 1; }\n");

        assertThatThrownBy(() -> files.save("functions/naming.js", "function a() { return 2; }\n", version))
                .isInstanceOfSatisfying(ChangedException.class, e -> assertThat(e.currentVersion()).isEqualTo(next));
        assertThat(Files.readString(ws.resolve("functions/naming.js"))).isEqualTo("function a() { return 1; }\n");
    }

    @Test
    @DisplayName("Each scenario's last result comes from the newest report that ran it")
    void testTreeLastResult() throws Exception {
        Files.writeString(ws.resolve("scenarios/sub/b.yml"), "name: b\n");
        Files.writeString(ws.resolve("scenarios/c.yaml"), "name: c\n");
        Files.writeString(ws.resolve("scenarios/d.yaml"), "name: d\n");
        writeResults("20261018-091000-lab", Instant.parse("2026-10-18T07:10:00Z"),
                "[" + result("a.yaml", true, null) + "," + result("sub/b.yml", false, "SETUP") + ","
                        + result("c.yaml", false, "FINDING") + "]");
        writeResults("20261019-143200-lab", Instant.parse("2026-10-19T12:32:00Z"),
                "[" + result("a.yaml", false, "FINDING") + "]");

        Node root = files.tree();

        Node scenarios = child(root, "scenarios");
        assertThat(child(scenarios, "scenarios/a.yaml").lastResult()).isEqualTo("finding");
        assertThat(child(child(scenarios, "scenarios/sub"), "scenarios/sub/b.yml").lastResult()).isEqualTo("setup");
        assertThat(child(scenarios, "scenarios/c.yaml").lastResult()).isEqualTo("finding");
        assertThat(child(scenarios, "scenarios/d.yaml").lastResult()).isNull();

        writeResults("20261020-080000-lab", Instant.parse("2026-10-20T06:00:00Z"),
                "[" + result("c.yaml", true, null) + "]");
        assertThat(child(child(files.tree(), "scenarios"), "scenarios/c.yaml").lastResult()).isEqualTo("passed");
    }

    @Test
    @DisplayName("A group file's node lists its test cases in order, each with its last result")
    void testGroupNodeListsCases() throws Exception {
        Files.writeString(ws.resolve("scenarios/g.yaml"), """
                name: g
                tests:
                  - name: create
                    steps:
                      - ldap.verify: {dn: "cn=a"}
                  - name: modify
                    steps:
                      - ldap.verify: {dn: "cn=a"}
                  - name: delete
                    steps:
                      - ldap.verify: {dn: "cn=a"}
                """);
        Files.writeString(ws.resolve("scenarios/broken.yaml"), "name: [unclosed\n");
        writeResults("20261018-091000-lab", Instant.parse("2026-10-18T07:10:00Z"),
                "[" + caseResult("g.yaml", "create", true, null) + "," + caseResult("g.yaml", "modify", false, "FINDING")
                        + "]");

        Node scenarios = child(files.tree(), "scenarios");

        Node group = child(scenarios, "scenarios/g.yaml");
        assertThat(group.testCases()).extracting(WorkspaceFiles.CaseNode::name, WorkspaceFiles.CaseNode::lastResult)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("create", "passed"),
                        org.assertj.core.groups.Tuple.tuple("modify", "finding"),
                        org.assertj.core.groups.Tuple.tuple("delete", null));
        assertThat(group.lastResult()).isEqualTo("finding");
        assertThat(child(scenarios, "scenarios/a.yaml").testCases()).isNull();

        // a newer run of one case that passes leaves the file at its worst case
        writeResults("20261019-091000-lab", Instant.parse("2026-10-19T07:10:00Z"),
                "[" + caseResult("g.yaml", "create", true, null) + "]");
        Node again = child(child(files.tree(), "scenarios"), "scenarios/g.yaml");
        assertThat(again.lastResult()).isEqualTo("finding");
        assertThat(again.testCases()).extracting(WorkspaceFiles.CaseNode::lastResult)
                .containsExactly("passed", "finding", null);
        assertThat(child(scenarios, "scenarios/broken.yaml").testCases()).isNull();
    }

    @Test
    @DisplayName("A newer failure of a group file as a whole wins: the file shows it, its cases show nothing")
    void testGroupWholeFileFailureWins() throws Exception {
        Files.writeString(ws.resolve("scenarios/g.yaml"), """
                name: g
                fixtures:
                  user:
                    generate: nope
                tests:
                  - name: create
                    steps:
                      - ldap.verify: {dn: "cn=a"}
                  - name: modify
                    steps:
                      - ldap.verify: {dn: "cn=a"}
                """);
        writeResults("20261018-091000-lab", Instant.parse("2026-10-18T07:10:00Z"),
                "[" + caseResult("g.yaml", "create", true, null) + "," + caseResult("g.yaml", "modify", true, null)
                        + "]");
        String wholeFile = "{\"name\":\"g.yaml\",\"sourceName\":\"g.yaml\",\"success\":false,\"durationMillis\":0,"
                + "\"steps\":[],\"cleanup\":[],\"failureDetail\":\"g.yaml: unknown generator\"}";
        writeResults("20261019-091000-lab", Instant.parse("2026-10-19T07:10:00Z"), "[" + wholeFile + "]");

        Node group = child(child(files.tree(), "scenarios"), "scenarios/g.yaml");

        assertThat(group.lastResult()).isEqualTo("setup");
        assertThat(group.testCases()).extracting(WorkspaceFiles.CaseNode::name, WorkspaceFiles.CaseNode::lastResult)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("create", null),
                        org.assertj.core.groups.Tuple.tuple("modify", null));

        // a newer run of one case: the cases' results count again, the whole-file failure is older
        writeResults("20261020-091000-lab", Instant.parse("2026-10-20T07:10:00Z"),
                "[" + caseResult("g.yaml", "create", false, "FINDING") + "]");
        Node again = child(child(files.tree(), "scenarios"), "scenarios/g.yaml");
        assertThat(again.lastResult()).isEqualTo("finding");
        assertThat(again.testCases()).extracting(WorkspaceFiles.CaseNode::lastResult)
                .containsExactly("finding", "passed");
    }

    @Test
    @DisplayName("Should show no result on a group file whose only results belong to a renamed case")
    void testRenamedCaseLeavesNoBadge() throws Exception {
        Files.writeString(ws.resolve("scenarios/g.yaml"), """
                name: g
                tests:
                  - name: create
                    steps:
                      - ldap.verify: {dn: "cn=a"}
                  - name: modify
                    steps:
                      - ldap.verify: {dn: "cn=a"}
                """);
        writeResults("20261018-091000-lab", Instant.parse("2026-10-18T07:10:00Z"),
                "[" + caseResult("g.yaml", "old", false, "FINDING") + "]");

        Node group = child(child(files.tree(), "scenarios"), "scenarios/g.yaml");

        assertThat(group.lastResult()).isNull();
        assertThat(group.testCases()).extracting(WorkspaceFiles.CaseNode::lastResult).containsExactly(null, null);
    }

    // --- delete ---------------------------------------------------------------------------------

    @Test
    @DisplayName("Delete with the version read removes the scenario file, in a subfolder too")
    void testDelete() throws Exception {
        Files.writeString(ws.resolve("scenarios/sub/b.yml"), "name: b\n");

        files.delete("scenarios/a.yaml", files.read("scenarios/a.yaml").version());
        files.delete("scenarios/sub/b.yml", files.read("scenarios/sub/b.yml").version());

        assertThat(ws.resolve("scenarios/a.yaml")).doesNotExist();
        assertThat(ws.resolve("scenarios/sub/b.yml")).doesNotExist();
        assertThat(ws.resolve("scenarios/sub")).isDirectory();
        assertProblem(() -> files.delete("scenarios/a.yaml", "0".repeat(64)), Problem.NOT_FOUND);
        assertThatThrownBy(() -> files.delete("scenarios/sub/c.yaml", null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Delete with an old version is refused with the current version, and the file is kept")
    void testDeleteStaleVersionRefused() throws Exception {
        String old = files.read("scenarios/a.yaml").version();
        Files.writeString(ws.resolve("scenarios/a.yaml"), "name: from git pull\n");

        assertThatThrownBy(() -> files.delete("scenarios/a.yaml", old)).isInstanceOfSatisfying(ChangedException.class,
                e -> assertThat(e.currentVersion())
                        .isEqualTo(WorkspaceFiles.version("name: from git pull\n".getBytes(StandardCharsets.UTF_8))));
        assertThat(Files.readString(ws.resolve("scenarios/a.yaml"))).isEqualTo("name: from git pull\n");
    }

    @Test
    @DisplayName("Delete refuses a scenario of the run that is going and keeps it; another scenario can go")
    void testDeleteRefusedDuringItsRun() throws Exception {
        Files.writeString(ws.resolve("scenarios/sub/b.yaml"), "name: b\n");
        List<String> asked = new ArrayList<>();
        java.util.function.Predicate<String> inRun = path -> {
            asked.add(path);
            return path.equals("scenarios/a.yaml");
        };

        assertProblem(() -> files.delete("scenarios/a.yaml", files.read("scenarios/a.yaml").version(), inRun),
                Problem.IN_RUN);
        assertThat(ws.resolve("scenarios/a.yaml")).exists();
        assertThat(asked).contains("scenarios/a.yaml");

        files.delete("scenarios/sub/b.yaml", files.read("scenarios/sub/b.yaml").version(), inRun);
        assertThat(ws.resolve("scenarios/sub/b.yaml")).doesNotExist();
    }

    @Test
    @DisplayName("Delete refuses config, secrets.env, folders, other files, escapes and links out; nothing is deleted")
    void testDeleteRefusals() throws Exception {
        Files.writeString(ws.resolve("config/application-lab.yml"), "x: 1\n");
        Files.writeString(ws.resolve("secrets.env"), "IDM_TEST_X=fake-value\n");
        Files.writeString(ws.resolve("scenarios/notes.txt"), "notes\n");
        Files.writeString(ws.resolve("top.yaml"), "x: 1\n");
        Files.createDirectories(ws.resolve("scenarios/folder.yaml"));
        Files.writeString(temp.resolve("outside.yaml"), "x: 1\n");
        String any = "0".repeat(64);

        assertProblem(() -> files.delete("config/application-lab.yml", version("x: 1\n")), Problem.NOT_DELETABLE);
        assertProblem(() -> files.delete("top.yaml", version("x: 1\n")), Problem.NOT_DELETABLE);
        assertProblem(() -> files.delete("scenarios/notes.txt", version("notes\n")), Problem.NOT_DELETABLE);
        assertProblem(() -> files.delete("scenarios", any), Problem.NOT_DELETABLE);
        assertProblem(() -> files.delete("scenarios/sub", any), Problem.NOT_DELETABLE);
        assertProblem(() -> files.delete("scenarios/folder.yaml", any), Problem.NOT_DELETABLE);
        assertProblem(() -> files.delete("secrets.env", any), Problem.SECRETS);
        assertProblem(() -> files.delete("scenarios/secrets.env", any), Problem.SECRETS);
        assertProblem(() -> files.delete("../outside.yaml", version("x: 1\n")), Problem.BAD_PATH);
        assertProblem(() -> files.delete("scenarios/../../outside.yaml", version("x: 1\n")), Problem.BAD_PATH);
        assertProblem(() -> files.delete("scenarios/missing.yaml", any), Problem.NOT_FOUND);
        boolean links = true;
        try {
            Files.createSymbolicLink(ws.resolve("scenarios/out.yaml"), temp.resolve("outside.yaml"));
            Files.createSymbolicLink(ws.resolve("scenarios/cfg.yaml"), ws.resolve("config/application-lab.yml"));
            Files.createSymbolicLink(ws.resolve("scenarios/env.yaml"), ws.resolve("secrets.env"));
        } catch (UnsupportedOperationException | IOException e) {
            links = false;
        }
        if (links) {
            assertProblem(() -> files.delete("scenarios/out.yaml", version("x: 1\n")), Problem.BAD_PATH);
            assertProblem(() -> files.delete("scenarios/cfg.yaml", version("x: 1\n")), Problem.NOT_DELETABLE);
            assertProblem(() -> files.delete("scenarios/env.yaml", any), Problem.SECRETS);
            assertThat(ws.resolve("scenarios/out.yaml")).exists();
            assertThat(ws.resolve("scenarios/cfg.yaml")).exists();
        }

        assertThat(ws.resolve("config/application-lab.yml")).exists();
        assertThat(ws.resolve("secrets.env")).exists();
        assertThat(ws.resolve("scenarios/notes.txt")).exists();
        assertThat(ws.resolve("top.yaml")).exists();
        assertThat(ws.resolve("scenarios/folder.yaml")).isDirectory();
        assertThat(ws.resolve("scenarios/sub")).isDirectory();
        assertThat(temp.resolve("outside.yaml")).exists();
    }

    @Test
    @DisplayName("Deleting a link inside scenarios/ to another scenario removes the link, not the scenario")
    void testDeleteLinkKeepsTarget() throws Exception {
        try {
            Files.createSymbolicLink(ws.resolve("scenarios/alias.yaml"), ws.resolve("scenarios/a.yaml"));
        } catch (UnsupportedOperationException | IOException e) {
            Assumptions.abort("no symbolic links here");
        }
        files.delete("scenarios/alias.yaml", files.read("scenarios/alias.yaml").version());
        assertThat(Files.exists(ws.resolve("scenarios/alias.yaml"), java.nio.file.LinkOption.NOFOLLOW_LINKS)).isFalse();
        assertThat(Files.readString(ws.resolve("scenarios/a.yaml"))).isEqualTo("name: a\n");
    }

    private static String version(String content) {
        return WorkspaceFiles.version(content.getBytes(StandardCharsets.UTF_8));
    }

    // --- helpers --------------------------------------------------------------------------------

    private static Node child(Node parent, String path) {
        return parent.children().stream().filter(n -> n.path().equals(path)).findFirst()
                .orElseThrow(() -> new AssertionError("no " + path + " in " + parent.path()));
    }

    private static Upload upload(String name, String content) {
        return new Upload(name, content.getBytes(StandardCharsets.UTF_8));
    }

    private static void assertProblem(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, Problem problem) {
        assertThatThrownBy(call).isInstanceOfSatisfying(FileException.class,
                e -> assertThat(e.problem()).isEqualTo(problem));
    }

    private void writeResults(String runId, Instant at, String json) throws IOException {
        Path file = Files.createDirectories(ws.resolve("reports").resolve(runId)).resolve("results.json");
        Files.writeString(file, json);
        Files.setLastModifiedTime(file, FileTime.from(at));
    }

    private static String caseResult(String sourceName, String testCase, boolean success, String kind) {
        return result(sourceName, success, kind).replaceFirst("\\{\"name\":\"[^\"]*\"",
                "{\"name\":\"" + testCase + "\",\"group\":\"g\",\"testCase\":\"" + testCase + "\"");
    }

    private static String result(String sourceName, boolean success, String kind) {
        String step = "{\"index\":0,\"type\":\"ldap.verify\",\"success\":" + success
                + (kind == null ? "" : ",\"failureKind\":\"" + kind + "\"") + "}";
        return "{\"name\":\"" + sourceName + "\",\"sourceName\":\"" + sourceName + "\",\"success\":" + success
                + ",\"durationMillis\":1,\"steps\":[" + step + "],\"cleanup\":[]}";
    }
}
