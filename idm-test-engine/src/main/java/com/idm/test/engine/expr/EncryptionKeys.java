package com.idm.test.engine.expr;

import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * The AES keys {@code encrypt('<name>', text)} can use (ITF-78), by name. Built by the runner from
 * {@code idm.test.encryption.<name>}; a key's bytes never appear in a message or {@link #toString}.
 */
public final class EncryptionKeys {

    public static final int DEFAULT_NONCE_LENGTH = 12;
    public static final int DEFAULT_TAG_BITS = 128;
    private static final Set<Integer> TAG_BITS = Set.of(96, 104, 112, 120, 128);
    private static final Set<Integer> KEY_BYTES = Set.of(16, 24, 32);

    /**
     * One key.
     *
     * @param key         the AES key: 16, 24 or 32 bytes
     * @param nonceLength the random nonce's length in bytes
     * @param tagBits     the GCM tag's length in bits
     */
    public record Key(byte[] key, int nonceLength, int tagBits) {

        @Override
        public String toString() {
            return "Key[key=***, nonceLength=" + nonceLength + ", tagBits=" + tagBits + "]";
        }
    }

    private final Map<String, Key> keys;

    private EncryptionKeys(Map<String, Key> keys) {
        this.keys = Map.copyOf(keys);
    }

    public static EncryptionKeys of(Map<String, Key> keys) {
        return new EncryptionKeys(keys);
    }

    public static EncryptionKeys empty() {
        return new EncryptionKeys(Map.of());
    }

    /** The configured names, sorted. */
    public Set<String> names() {
        return new TreeSet<>(keys.keySet());
    }

    /** The key named {@code name}, or empty. */
    public Optional<Key> get(String name) {
        return Optional.ofNullable(keys.get(name));
    }

    /**
     * What is wrong with a key's settings, as a message key whose only argument is the key's name,
     * or empty when they are usable. Never echoes the key.
     *
     * @param base64      the key, Base64
     * @param nonceLength the nonce's length in bytes, or null for {@value #DEFAULT_NONCE_LENGTH}
     * @param tagBits     the tag's length in bits, or null for {@value #DEFAULT_TAG_BITS}
     */
    public static Optional<String> problem(String base64, Integer nonceLength, Integer tagBits) {
        byte[] key;
        try {
            key = base64 == null ? null : Base64.getDecoder().decode(base64.strip());
        } catch (IllegalArgumentException e) {
            key = null;
        }
        if (key == null) {
            return Optional.of("engine.expr.encrypt.keyNotBase64");
        }
        if (!KEY_BYTES.contains(key.length)) {
            return Optional.of("engine.expr.encrypt.keyLength");
        }
        if (nonceLength != null && (nonceLength < 1 || nonceLength > 64)) {
            return Optional.of("engine.expr.encrypt.nonceLength");
        }
        if (tagBits != null && !TAG_BITS.contains(tagBits)) {
            return Optional.of("engine.expr.encrypt.tagLength");
        }
        return Optional.empty();
    }

    /**
     * @throws IllegalArgumentException naming the problem's message key (never the key) when
     *                                  {@link #problem} is not empty
     */
    public static Key key(String base64, Integer nonceLength, Integer tagBits) {
        problem(base64, nonceLength, tagBits).ifPresent(problem -> {
            throw new IllegalArgumentException(problem);
        });
        return new Key(Base64.getDecoder().decode(base64.strip()),
                nonceLength == null ? DEFAULT_NONCE_LENGTH : nonceLength,
                tagBits == null ? DEFAULT_TAG_BITS : tagBits);
    }

    @Override
    public String toString() {
        return "EncryptionKeys" + names();
    }
}
