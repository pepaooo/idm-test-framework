package com.idm.test.connector.exec.remote;

import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.config.keys.PublicKeyEntry;
import org.apache.sshd.common.config.keys.PublicKeyEntryResolver;
import org.apache.sshd.common.digest.BuiltinDigests;

import java.security.PublicKey;
import java.util.Base64;
import java.util.List;
import java.util.Set;

/**
 * A host's public key as pinned in the settings ({@code host-key}), in OpenSSH form:
 * {@code <type> <base64> [comment]}, as {@code ssh-keyscan} prints it. The comment is ignored. A connection
 * is accepted only when the server presents exactly this key (ADR 0009); the client offers the server only
 * this key's signature algorithms, so it cannot present another key it also has. An RSA key is verified only
 * with SHA-2 signatures.
 */
public final class HostKey {

    private static final Set<String> TYPES = Set.of("ssh-ed25519", "ecdsa-sha2-nistp256", "ecdsa-sha2-nistp384",
            "ecdsa-sha2-nistp521", "ssh-rsa");

    private final String type;
    private final String base64;
    private final PublicKey publicKey;

    private HostKey(String type, String base64, PublicKey publicKey) {
        this.type = type;
        this.base64 = base64;
        this.publicKey = publicKey;
    }

    /**
     * @throws IllegalArgumentException with a reason that never quotes the key
     */
    public static HostKey parse(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("host-key is empty");
        }
        if (text.strip().contains("\n") || text.strip().contains("\r")) {
            throw new IllegalArgumentException("host-key must be one key on one line");
        }
        String[] parts = text.strip().split("\\s+");
        if (parts.length < 2) {
            throw new IllegalArgumentException("host-key must be <type> <base64>, as ssh-keyscan prints it");
        }
        String type = parts[0];
        if (!TYPES.contains(type)) {
            throw new IllegalArgumentException("host-key type " + type + " is not supported; use ssh-ed25519, "
                    + "ecdsa-sha2-nistp256/384/521 or ssh-rsa");
        }
        try {
            Base64.getDecoder().decode(parts[1]);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("host-key is not valid base64");
        }
        PublicKey key;
        try {
            key = PublicKeyEntry.parsePublicKeyEntry(type + " " + parts[1])
                    .resolvePublicKey(null, null, PublicKeyEntryResolver.FAILING);
        } catch (Exception e) {
            throw new IllegalArgumentException("host-key cannot be read as a " + type + " key");
        }
        if (key == null || !type.equals(KeyUtils.getKeyType(key))) {
            throw new IllegalArgumentException("host-key does not hold a " + type + " key");
        }
        return new HostKey(type, parts[1], key);
    }

    /** @return the type as written; an RSA key is {@code ssh-rsa} */
    public String type() {
        return type;
    }

    public PublicKey publicKey() {
        return publicKey;
    }

    /** @return {@code <type> <base64>}, without the comment */
    public String normalized() {
        return type + " " + base64;
    }

    /** @return {@code SHA256:<base64, no padding>}, as {@code ssh-keygen -l} prints it */
    public String fingerprint() {
        return fingerprint(publicKey);
    }

    public static String fingerprint(PublicKey key) {
        return KeyUtils.getFingerPrint(BuiltinDigests.sha256, key);
    }

    /** @return whether {@code presented} is exactly this key */
    public boolean matches(PublicKey presented) {
        return presented != null && KeyUtils.compareKeys(publicKey, presented);
    }

    /** @return the signature algorithms the client accepts from the server for this key */
    public List<String> signatureAlgorithms() {
        return type.equals("ssh-rsa") ? List.of("rsa-sha2-512", "rsa-sha2-256") : List.of(type);
    }
}
