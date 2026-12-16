package com.idm.test.runner.functions;

import com.idm.test.engine.functions.FunctionSource;
import com.idm.test.wiring.FunctionSources;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * What one approval of a function library covers, as a SHA-256: every library file (name and bytes), every JAR
 * in {@code functions/lib/} (name and bytes), the effective allow-list and the settings as written, a secret by
 * its reference rather than its value. Any change to these needs a new approval; a new secret value does not.
 */
public final class LibraryHash {

    private LibraryHash() {
    }

    /** The hash of the library in {@code functionsDir} (its files and {@code lib/} JARs) with {@code settings}. */
    public static String of(Path functionsDir, FunctionSettings settings) {
        return of(FunctionSources.fromDirectory(functionsDir), FunctionJars.read(functionsDir.resolve("lib")), settings);
    }

    /**
     * The hash of the library files {@code sources}, the JARs {@code jars} and {@code settings}, all as already
     * read: a run hashes the very bytes it loads.
     */
    public static String of(List<FunctionSource> sources, List<FunctionJars.Jar> jars, FunctionSettings settings) {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        text(digest, "idmtest function library 1");
        text(digest, "files");
        count(digest, sources.size());
        for (FunctionSource source : sources) {
            text(digest, source.name());
            bytes(digest, source.bytes());
        }
        text(digest, "jars");
        count(digest, jars.size());
        for (FunctionJars.Jar jar : jars) {
            text(digest, jar.name());
            bytes(digest, jar.bytes());
        }
        text(digest, "java-classes");
        count(digest, settings.javaClasses().size());
        settings.javaClasses().forEach(pattern -> text(digest, pattern));
        text(digest, "settings");
        count(digest, settings.settingsAsWritten().size());
        for (Map.Entry<String, String> setting : settings.settingsAsWritten().entrySet()) {
            text(digest, setting.getKey());
            text(digest, setting.getValue());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void text(MessageDigest digest, String text) {
        bytes(digest, text.getBytes(StandardCharsets.UTF_8));
    }

    /** Length-prefixed, so no two different sequences of fields digest alike. */
    private static void bytes(MessageDigest digest, byte[] bytes) {
        count(digest, bytes.length);
        digest.update(bytes);
    }

    private static void count(MessageDigest digest, long n) {
        digest.update(ByteBuffer.allocate(Long.BYTES).putLong(n).array());
    }
}
