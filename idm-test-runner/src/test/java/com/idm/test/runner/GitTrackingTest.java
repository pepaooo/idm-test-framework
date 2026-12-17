package com.idm.test.runner;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("GitTracking")
class GitTrackingTest {

    @BeforeAll
    static void requireGit() {
        Assumptions.assumeTrue(gitAvailable(), "git is not on the PATH");
    }

    @Test
    @DisplayName("Should tell tracked files from untracked ones and non-repositories")
    void testIsTracked(@TempDir Path temp) throws Exception {
        Path repo = Files.createDirectories(temp.resolve("my repo"));
        Files.writeString(repo.resolve("secrets.env"), "A=1\n");
        Files.writeString(repo.resolve("other.txt"), "x\n");
        git(repo, "init", "-q");
        git(repo, "add", "secrets.env");
        git(repo, "-c", "user.name=t", "-c", "user.email=t@example.com", "-c", "commit.gpgsign=false",
                "-c", "core.hooksPath=" + Files.createDirectories(temp.resolve("nohooks")), "commit", "-q", "-m", "x");

        assertThat(GitTracking.isTracked(repo, repo.resolve("secrets.env"))).isTrue();
        assertThat(GitTracking.isTracked(repo, repo.resolve("other.txt"))).isFalse();

        Path plain = Files.createDirectories(temp.resolve("plain"));
        Files.writeString(plain.resolve("secrets.env"), "A=1\n");
        assertThat(GitTracking.isTracked(plain, plain.resolve("secrets.env"))).isFalse();
    }

    @Test
    @DisplayName("Should read a file name that looks like a git option or a pattern as the name itself")
    void testOptionLikeAndPatternNames(@TempDir Path temp) throws Exception {
        Path repo = Files.createDirectories(temp.resolve("repo"));
        Files.writeString(repo.resolve("-v.jar"), "x");
        Files.writeString(repo.resolve("--cached.jar"), "x");
        Files.writeString(repo.resolve("a.jar"), "x");
        Files.writeString(repo.resolve("[ab].jar"), "x");
        git(repo, "init", "-q");
        git(repo, "add", "--", "-v.jar", "--cached.jar", "a.jar");

        assertThat(GitTracking.isTracked(repo, repo.resolve("-v.jar"))).isTrue();
        assertThat(GitTracking.isTracked(repo, repo.resolve("--cached.jar"))).isTrue();
        assertThat(GitTracking.isTracked(repo, repo.resolve("[ab].jar"))).isFalse();
    }

    private static final String NO_GIT_CONFIG =
            System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).startsWith("windows") ? "NUL" : "/dev/null";

    private static void git(Path dir, String... args) throws Exception {
        String[] command = new String[args.length + 3];
        command[0] = "git";
        command[1] = "-C";
        command[2] = dir.toString();
        System.arraycopy(args, 0, command, 3, args.length);
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD);
        // The developer's own Git settings (a global ignore of *.jar, hooks, signing) must not change the test.
        builder.environment().put("GIT_CONFIG_GLOBAL", NO_GIT_CONFIG);
        builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        Process p = builder.start();
        assertThat(p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        assertThat(p.exitValue()).isZero();
    }

    private static boolean gitAvailable() {
        try {
            Process p = new ProcessBuilder("git", "--version").redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            return p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }
}
